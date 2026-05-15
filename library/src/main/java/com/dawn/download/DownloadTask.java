package com.dawn.download;

import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 下载任务
 * <p>
 * 封装单个文件的完整下载流程：
 * <ol>
 *   <li>HEAD 请求获取文件大小 / 是否支持 Range</li>
 *   <li>按线程数切分分段，预分配文件空间</li>
 *   <li>多线程并行分段下载（每段独立重试）</li>
 *   <li>汇总进度并节流回调</li>
 *   <li>支持暂停 / 取消 / 跨进程断点续传（元数据持久化）</li>
 * </ol>
 * </p>
 *
 * <p>元数据文件位于 {@code <savePath>.download}，下载完成后自动删除。</p>
 *
 * @author dawn
 * @version 1.0
 */
public class DownloadTask {

    // ==================== 错误码 ====================

    /** 未知错误 */
    public static final int ERROR_UNKNOWN       = -1;
    /** 网络 / HTTP 错误 */
    public static final int ERROR_NETWORK       = 1001;
    /** IO 读写错误 */
    public static final int ERROR_IO            = 1002;
    /** 非法 URL */
    public static final int ERROR_INVALID_URL   = 1003;
    /** 存储空间不足 */
    public static final int ERROR_NO_SPACE      = 1004;

    // ==================== 字段 ====================

    private final String          url;
    private final String          savePath;
    private final int             threadCount;
    private final int             retryCount;
    private final DownloadConfig  config;
    private volatile DownloadCallback callback;

    private final Handler         mainHandler;

    private volatile DownloadState          state;
    private volatile long                   totalSize;      // -1 = 未知
    private final    AtomicLong             downloadedSize;
    private final    AtomicInteger          completedSegments;
    private final    AtomicInteger          failedSegments;
    /** 因暂停/取消提前退出的分段数（区别于正常完成和失败） */
    private final    AtomicInteger          stoppedSegments;

    /**
     * 文件信息缓存（首次查询后保存，resume 重启时无需重复 HEAD 请求）
     * fileInfoQueried = true 后 supportRangeCache / totalSize 均已有效
     */
    private volatile boolean fileInfoQueried   = false;
    private volatile boolean supportRangeCache = false;

    /** 进度节流：上次回调的时间戳 */
    private volatile long lastProgressTime;

    private List<DownloadSegmentInfo>    segments;
    private List<SegmentDownloadThread>  threads;
    private Thread                       coordinatorThread;

    // ==================== 构造 ====================

    DownloadTask(String url,
                 String savePath,
                 int threadCount,
                 int retryCount,
                 DownloadConfig config,
                 DownloadCallback callback) {
        this.url               = url;
        this.savePath          = savePath;
        this.threadCount       = Math.min(10, Math.max(1, threadCount));
        this.retryCount        = Math.max(0, retryCount);
        this.config            = config;
        this.callback          = callback;
        this.mainHandler       = new Handler(Looper.getMainLooper());
        this.state             = DownloadState.IDLE;
        this.totalSize         = -1;
        this.downloadedSize    = new AtomicLong(0);
        this.completedSegments = new AtomicInteger(0);
        this.failedSegments    = new AtomicInteger(0);
        this.stoppedSegments   = new AtomicInteger(0);
    }

    // ==================== 公开属性 ====================

    public String        getUrl()            { return url; }
    public String        getSavePath()       { return savePath; }
    public DownloadState getState()          { return state; }
    public long          getTotalSize()      { return totalSize; }
    public long          getDownloadedSize() { return downloadedSize.get(); }

    /** 更新回调（用于 resume 时传入新的回调对象） */
    void updateCallback(DownloadCallback newCallback) { this.callback = newCallback; }

    // ==================== 生命周期控制 ====================

    /** 启动下载（幂等，重复调用无效） */
    void start() {
        if (state == DownloadState.DOWNLOADING || state == DownloadState.COMPLETED) return;
        state = DownloadState.DOWNLOADING;
        coordinatorThread = new Thread(this::runDownload, "DL-Coordinator");
        coordinatorThread.setDaemon(true);
        coordinatorThread.start();
    }

    /** 暂停下载（支持断点续传） */
    void pause() {
        if (state != DownloadState.DOWNLOADING) return;
        state = DownloadState.PAUSED;
        if (threads != null) {
            for (SegmentDownloadThread t : threads) t.pauseThread();
        }
        // 持久化当前分段进度
        if (config.isEnableBreakpoint() && segments != null) {
            saveBreakpointMeta();
        }
        notifyPause();
    }

    /** 取消下载（清理临时文件） */
    void cancel() {
        if (state == DownloadState.CANCELLED) return;
        DownloadState prev = state;
        state = DownloadState.CANCELLED;
        if (threads != null) {
            for (SegmentDownloadThread t : threads) t.cancelThread();
        }
        if (coordinatorThread != null) coordinatorThread.interrupt();
        deleteFiles();
        if (prev != DownloadState.CANCELLED) notifyCancel();
    }

    /**
     * 从暂停中恢复（断点续传）
     * <p>
     * 若分段线程仍在自旋等待（pause 后未退出），直接 resume 它们；<br>
     * 若线程已退出（pause 后 onSegmentStopped 触发了 countDown，协调线程已返回），
     * 重新调用 {@link #start()} 拉起新协调线程，该线程会从 .download 元数据恢复断点。
     * </p>
     * <p><b>注意</b>：此处不提前将 state 设为 DOWNLOADING，
     * 由 start() 或线程恢复后的逻辑负责更新，避免 start() 幂等检查误判。</p>
     */
    void resume() {
        if (state != DownloadState.PAUSED) return;

        boolean anyAlive = false;
        if (threads != null) {
            for (SegmentDownloadThread t : threads) {
                if (t.isAlive()) {
                    anyAlive = true;
                }
            }
        }

        if (anyAlive) {
            // 线程还在自旋等待，直接唤醒
            state = DownloadState.DOWNLOADING;
            for (SegmentDownloadThread t : threads) {
                t.resumeThread();
            }
        } else {
            // 线程已全部退出（协调线程也已因 PAUSED 返回）
            // start() 会将 state 设为 DOWNLOADING 并重新拉起协调线程
            start();
        }
    }

    // ==================== 核心下载流程 ====================

    private void runDownload() {
        try {
            // ① 获取文件信息（首次查询；resume 重启时复用缓存，避免重复 HEAD 请求和重触 onStart）
            final boolean supportRange;
            if (!fileInfoQueried) {
                FileInfo fileInfo = queryFileInfo();
                totalSize          = fileInfo.contentLength;
                supportRangeCache  = fileInfo.supportRange && totalSize > 0;
                fileInfoQueried    = true;
                supportRange       = supportRangeCache;
                notifyStart(totalSize);
            } else {
                // 续传重启路径：文件信息已知，仅重置计数器
                supportRange = supportRangeCache;
            }

            // ② 准备输出文件目录
            File saveFile = new File(savePath);
            File parentDir = saveFile.getParentFile();
            if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
                failWith(ERROR_IO, "无法创建保存目录: " + (parentDir.getAbsolutePath()));
                return;
            }

            // ③ 构建（或恢复）分段信息
            int actualThreads = supportRange ? threadCount : 1;
            segments = loadOrBuildSegments(totalSize, actualThreads, supportRange);

            // ④ 预分配文件空间（仅首次且支持 Range 时）
            if (supportRange && !saveFile.exists()) {
                preallocateFile(savePath, totalSize);
            }

            // ⑤ 重置已下载统计（恢复时要加上已完成的字节数）
            long alreadyDownloaded = 0;
            for (DownloadSegmentInfo seg : segments) {
                alreadyDownloaded += seg.downloadedSize;
            }
            downloadedSize.set(alreadyDownloaded);
            completedSegments.set(0);
            failedSegments.set(0);
            stoppedSegments.set(0);

            // ⑥ 启动各分段线程
            List<DownloadSegmentInfo> pendingSegs = new ArrayList<>();
            for (DownloadSegmentInfo seg : segments) {
                if (!seg.isCompleted()) pendingSegs.add(seg);
                else completedSegments.incrementAndGet();
            }

            if (pendingSegs.isEmpty()) {
                // 全部分段已完成（断点续传场景）
                onAllSegmentsDone();
                return;
            }

            CountDownLatch latch = new CountDownLatch(pendingSegs.size());
            threads = new ArrayList<>(pendingSegs.size());

            for (DownloadSegmentInfo seg : pendingSegs) {
                SegmentDownloadThread thread = new SegmentDownloadThread(
                        url, savePath, seg, config, retryCount,
                        buildSegmentListener(latch));
                threads.add(thread);
                thread.start();
            }

            // ⑦ 等待全部分段完成
            latch.await();

            if (state == DownloadState.CANCELLED) return;

            // 竞态修复：pause() 可能在所有分段刚好全部完成的瞬间被调用，
            // 此时 state==PAUSED 但实际已无任何分段被中断（stoppedSegments==0）。
            // 若无分段被中断，应继续走完成逻辑而不是静默返回。
            if (state == DownloadState.PAUSED && stoppedSegments.get() > 0) return;

            onAllSegmentsDone();

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (state != DownloadState.CANCELLED && state != DownloadState.PAUSED) {
                failWith(ERROR_NETWORK, e.getMessage() != null ? e.getMessage() : "网络错误");
            }
        }
    }

    private void onAllSegmentsDone() {
        if (failedSegments.get() > 0) {
            deleteFiles();
            failWith(ERROR_NETWORK, "下载失败：" + failedSegments.get() + " 个分段出错");
        } else {
            deleteBreakpointMeta();
            state = DownloadState.COMPLETED;
            notifySuccess(savePath);
        }
    }

    // ==================== 分段监听器 ====================

    private SegmentDownloadThread.SegmentListener buildSegmentListener(CountDownLatch latch) {
        return new SegmentDownloadThread.SegmentListener() {

            @Override
            public void onSegmentProgress(int segmentIndex, long deltaBytes) {
                long downloaded = downloadedSize.addAndGet(deltaBytes);
                long now = System.currentTimeMillis();
                if (now - lastProgressTime >= config.getProgressIntervalMs()) {
                    lastProgressTime = now;
                    int percent = (totalSize > 0) ? (int) (downloaded * 100L / totalSize) : -1;
                    notifyProgress(downloaded, totalSize, percent);
                    // 持久化分段进度（断点续传）
                    if (config.isEnableBreakpoint()) {
                        saveBreakpointMeta();
                    }
                }
            }

            @Override
            public void onSegmentCompleted(int segmentIndex) {
                completedSegments.incrementAndGet();
                latch.countDown();
            }

            @Override
            public void onSegmentFailed(int segmentIndex, String errorMessage) {
                failedSegments.incrementAndGet();
                latch.countDown();
            }

            @Override
            public void onSegmentRetry(int segmentIndex, int retryIndex, int maxRetry) {
                notifyRetry(retryIndex, maxRetry);
            }

            @Override
            public void onSegmentStopped(int segmentIndex) {
                // 暂停或取消导致分段提前退出，记录数量（用于区分竞态场景）并 countDown
                stoppedSegments.incrementAndGet();
                latch.countDown();
            }
        };
    }

    // ==================== 文件信息查询 ====================

    private static class FileInfo {
        long    contentLength = -1;
        boolean supportRange  = false;
    }

    private FileInfo queryFileInfo() throws Exception {
        FileInfo info = new FileInfo();

        // 先尝试 HEAD 请求（轻量，不下载 body）
        HttpURLConnection conn = null;
        try {
            conn = openConnection("HEAD");
            conn.connect();
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                info.contentLength = conn.getContentLengthLong();
                String acceptRanges = conn.getHeaderField("Accept-Ranges");
                info.supportRange = "bytes".equalsIgnoreCase(acceptRanges);
                return info;
            }
        } catch (Exception ignored) {
            // HEAD 失败则降级使用 GET
        } finally {
            if (conn != null) conn.disconnect();
        }

        // 降级：用 Range 0-0 的 GET 请求探测
        try {
            conn = openConnection("GET");
            conn.setRequestProperty("Range", "bytes=0-0");
            conn.connect();
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_PARTIAL) {
                // Content-Range: bytes 0-0/<total>
                String contentRange = conn.getHeaderField("Content-Range");
                if (contentRange != null && contentRange.contains("/")) {
                    String totalStr = contentRange.substring(contentRange.lastIndexOf('/') + 1).trim();
                    try { info.contentLength = Long.parseLong(totalStr); } catch (NumberFormatException ignored) { }
                }
                info.supportRange = true;
            } else if (code >= 200 && code < 300) {
                info.contentLength = conn.getContentLengthLong();
                info.supportRange  = false;
            } else {
                throw new Exception("HTTP " + code);
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
        return info;
    }

    private HttpURLConnection openConnection(String method) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(config.getConnectTimeout());
        conn.setReadTimeout(config.getReadTimeout());
        conn.setRequestProperty("User-Agent", "LDownloadUtil/1.0");
        return conn;
    }

    // ==================== 分段构建与断点续传 ====================

    private List<DownloadSegmentInfo> loadOrBuildSegments(long fileSize,
                                                           int count,
                                                           boolean supportRange) {
        // 断点续传：尝试从元数据文件恢复
        if (config.isEnableBreakpoint()) {
            List<DownloadSegmentInfo> restored = loadBreakpointMeta();
            if (restored != null && !restored.isEmpty()) return restored;
        }
        return buildSegments(fileSize, count, supportRange);
    }

    private List<DownloadSegmentInfo> buildSegments(long fileSize, int count, boolean supportRange) {
        List<DownloadSegmentInfo> list = new ArrayList<>();
        if (!supportRange || fileSize <= 0 || count <= 1) {
            list.add(new DownloadSegmentInfo(0, 0, fileSize > 0 ? fileSize - 1 : -1, supportRange && fileSize > 0));
        } else {
            long segmentSize = fileSize / count;
            for (int i = 0; i < count; i++) {
                long start = i * segmentSize;
                long end   = (i == count - 1) ? fileSize - 1 : (start + segmentSize - 1);
                list.add(new DownloadSegmentInfo(i, start, end, true));
            }
        }
        return list;
    }

    // ==================== 断点元数据持久化 ====================

    /** 元数据文件路径，与下载文件同级，扩展名 .download */
    private String metaFilePath() {
        return savePath + ".download";
    }

    private synchronized void saveBreakpointMeta() {
        if (segments == null) return;
        Properties props = new Properties();
        props.setProperty("total_size",   String.valueOf(totalSize));
        props.setProperty("thread_count", String.valueOf(threadCount));
        props.setProperty("segment_count", String.valueOf(segments.size()));
        for (DownloadSegmentInfo seg : segments) {
            String prefix = "seg." + seg.segmentIndex + ".";
            props.setProperty(prefix + "start",      String.valueOf(seg.startPos));
            props.setProperty(prefix + "end",        String.valueOf(seg.endPos));
            props.setProperty(prefix + "downloaded", String.valueOf(seg.downloadedSize));
            props.setProperty(prefix + "useRange",   String.valueOf(seg.useRange));
            props.setProperty(prefix + "completed",  String.valueOf(seg.isCompleted()));
        }
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(metaFilePath());
            props.store(fos, "LDownloadUtil breakpoint metadata");
        } catch (IOException e) {
            e.printStackTrace();
        } finally {
            closeQuietly(fos);
        }
    }

    private List<DownloadSegmentInfo> loadBreakpointMeta() {
        File metaFile = new File(metaFilePath());
        if (!metaFile.exists()) return null;
        // 如果目标文件不存在，元数据也无效
        if (!new File(savePath).exists()) {
            metaFile.delete();
            return null;
        }
        Properties props = new Properties();
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(metaFile);
            props.load(fis);
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        } finally {
            closeQuietly(fis);
        }

        try {
            int segCount = Integer.parseInt(props.getProperty("segment_count", "0"));
            if (segCount <= 0) return null;

            List<DownloadSegmentInfo> list = new ArrayList<>(segCount);
            for (int i = 0; i < segCount; i++) {
                String prefix = "seg." + i + ".";
                long    start      = Long.parseLong(props.getProperty(prefix + "start",      "0"));
                long    end        = Long.parseLong(props.getProperty(prefix + "end",        "-1"));
                long    downloaded = Long.parseLong(props.getProperty(prefix + "downloaded", "0"));
                boolean useRange   = Boolean.parseBoolean(props.getProperty(prefix + "useRange",  "true"));
                boolean completed  = Boolean.parseBoolean(props.getProperty(prefix + "completed", "false"));

                DownloadSegmentInfo seg = new DownloadSegmentInfo(i, start, end, useRange);
                seg.downloadedSize = downloaded;
                seg.completed      = completed;
                list.add(seg);
            }
            return list;
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    private void deleteBreakpointMeta() {
        new File(metaFilePath()).delete();
    }

    // ==================== 文件操作 ====================

    private void preallocateFile(String path, long size) {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(path, "rw");
            raf.setLength(size);
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            closeQuietly(raf);
        }
    }

    private void deleteFiles() {
        new File(savePath).delete();
        deleteBreakpointMeta();
    }

    // ==================== 回调（均切换到主线程） ====================

    private void failWith(int code, String msg) {
        state = DownloadState.FAILED;
        notifyFailure(code, msg);
    }

    private void notifyStart(long size) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onStart(url, size));
    }

    private void notifyProgress(long downloaded, long total, int percent) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onProgress(url, downloaded, total, percent));
    }

    private void notifySuccess(String path) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onSuccess(url, path));
    }

    private void notifyFailure(int code, String msg) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onFailure(url, code, msg));
    }

    private void notifyPause() {
        if (callback == null) return;
        mainHandler.post(() -> callback.onPause(url));
    }

    private void notifyCancel() {
        if (callback == null) return;
        mainHandler.post(() -> callback.onCancel(url));
    }

    private void notifyRetry(int retryIndex, int maxRetry) {
        if (callback == null) return;
        mainHandler.post(() -> callback.onRetry(url, retryIndex, maxRetry));
    }

    // ==================== 工具 ====================

    private void closeQuietly(AutoCloseable... closeables) {
        for (AutoCloseable c : closeables) {
            if (c != null) { try { c.close(); } catch (Exception ignored) { } }
        }
    }
}
