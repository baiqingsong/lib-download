package com.dawn.download;

import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 分段下载线程
 * <p>
 * 负责下载文件的某一分段字节范围，支持：
 * <ul>
 *   <li>Range 请求头（多线程分段下载）</li>
 *   <li>暂停 / 取消 / 恢复</li>
 *   <li>单分段重试（指数退避）</li>
 *   <li>写入 {@link RandomAccessFile} 的指定偏移位置（断点续传）</li>
 * </ul>
 * </p>
 *
 * @author dawn
 * @version 1.0
 */
class SegmentDownloadThread extends Thread {

    // ==================== 内部监听接口 ====================

    /**
     * 分段下载事件监听，由 {@link DownloadTask} 实现以汇总进度
     */
    interface SegmentListener {
        /**
         * 有新数据写入
         *
         * @param segmentIndex 分段索引
         * @param deltaBytes   本次写入的字节数
         */
        void onSegmentProgress(int segmentIndex, long deltaBytes);

        /**
         * 分段下载完成
         *
         * @param segmentIndex 分段索引
         */
        void onSegmentCompleted(int segmentIndex);

        /**
         * 分段下载失败（已耗尽重试）
         *
         * @param segmentIndex 分段索引
         * @param errorMessage 错误信息
         */
        void onSegmentFailed(int segmentIndex, String errorMessage);

        /**
         * 分段正在重试
         *
         * @param segmentIndex 分段索引
         * @param retryIndex   当前重试次数（1-based）
         * @param maxRetry     最大重试次数
         */
        void onSegmentRetry(int segmentIndex, int retryIndex, int maxRetry);

        /**
         * 分段因暂停或取消而提前退出（非完成、非失败）
         * <p>调用方需据此释放 CountDownLatch，避免协调线程死锁。</p>
         *
         * @param segmentIndex 分段索引
         */
        void onSegmentStopped(int segmentIndex);
    }

    // ==================== 内部异常 ====================

    static final class PauseException    extends Exception { PauseException()  { super(null, null, true, false); } }
    static final class CancelException   extends Exception { CancelException() { super(null, null, true, false); } }

    // ==================== 字段 ====================

    private final String              downloadUrl;
    private final String              filePath;
    private final DownloadSegmentInfo segmentInfo;
    private final DownloadConfig      config;
    private final int                 maxRetry;
    private final SegmentListener     listener;

    private volatile boolean paused    = false;
    private volatile boolean cancelled = false;

    // ==================== 构造 ====================

    SegmentDownloadThread(String downloadUrl,
                          String filePath,
                          DownloadSegmentInfo segmentInfo,
                          DownloadConfig config,
                          int maxRetry,
                          SegmentListener listener) {
        super("DL-Seg-" + segmentInfo.segmentIndex);
        this.downloadUrl = downloadUrl;
        this.filePath    = filePath;
        this.segmentInfo = segmentInfo;
        this.config      = config;
        this.maxRetry    = maxRetry;
        this.listener    = listener;
        setDaemon(true);
    }

    // ==================== 控制方法 ====================

    /** 暂停（线程会在下次 buffer 写入时感知并停止） */
    void pauseThread()  { paused    = true; }

    /** 取消（线程会在下次 buffer 写入时感知并停止） */
    void cancelThread() { cancelled = true; }

    /** 恢复（恢复已暂停的线程循环） */
    void resumeThread() { paused = false; }

    // ==================== 线程逻辑 ====================

    @Override
    public void run() {
        // 已完成的分段直接返回（断点续传场景）
        if (segmentInfo.isCompleted()) {
            listener.onSegmentCompleted(segmentInfo.segmentIndex);
            return;
        }

        String lastError = "未知错误";
        int attempt = 0;

        while (attempt <= maxRetry) {
            if (cancelled) return;
            if (paused) {
                listener.onSegmentStopped(segmentInfo.segmentIndex);
                return;
            }
            try {
                doDownload();
                return; // 成功退出
            } catch (PauseException e) {
                listener.onSegmentStopped(segmentInfo.segmentIndex);
                return; // 暂停，非失败
            } catch (CancelException e) {
                listener.onSegmentStopped(segmentInfo.segmentIndex);
                return; // 取消，非失败
            } catch (Exception e) {
                lastError = (e.getMessage() != null) ? e.getMessage() : e.getClass().getSimpleName();
                attempt++;
                if (attempt <= maxRetry && !cancelled && !paused) {
                    listener.onSegmentRetry(segmentInfo.segmentIndex, attempt, maxRetry);
                    // 指数退避：1s, 2s, 4s …（最大 8s），每 200ms 检测一次暂停/取消
                    long backoff  = Math.min(1000L * (1 << (attempt - 1)), 8000L);
                    long deadline = System.currentTimeMillis() + backoff;
                    while (System.currentTimeMillis() < deadline) {
                        if (cancelled) {
                            listener.onSegmentStopped(segmentInfo.segmentIndex);
                            return;
                        }
                        if (paused) {
                            listener.onSegmentStopped(segmentInfo.segmentIndex);
                            return;
                        }
                        try {
                            Thread.sleep(Math.min(200, deadline - System.currentTimeMillis()));
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
            }
        }

        // 耗尽重试次数
        if (!cancelled && !paused) {
            listener.onSegmentFailed(segmentInfo.segmentIndex, lastError);
        }
    }

    // ==================== 核心下载逻辑 ====================

    private void doDownload() throws Exception {
        HttpURLConnection conn = null;
        InputStream       is   = null;
        RandomAccessFile  raf  = null;
        try {
            URL url = new URL(downloadUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(config.getConnectTimeout());
            conn.setReadTimeout(config.getReadTimeout());
            conn.setRequestProperty("User-Agent", "LDownloadUtil/1.0");

            long currentPos = segmentInfo.getCurrentPos();

            if (segmentInfo.useRange) {
                // Range: bytes=<currentPos>-<endPos>
                conn.setRequestProperty("Range",
                        "bytes=" + currentPos + "-" + segmentInfo.endPos);
            }

            int responseCode = conn.getResponseCode();
            // 206 Partial Content 或 200 OK 均可接受
            if (responseCode != HttpURLConnection.HTTP_PARTIAL
                    && responseCode != HttpURLConnection.HTTP_OK) {
                throw new Exception("HTTP " + responseCode);
            }

            is  = conn.getInputStream();
            raf = new RandomAccessFile(filePath, "rw");
            raf.seek(currentPos);

            byte[] buffer = new byte[config.getBufferSize()];
            int    len;
            while ((len = is.read(buffer)) != -1) {
                if (cancelled) throw new CancelException();

                // 暂停时原地自旋等待
                while (paused) {
                    if (cancelled) throw new CancelException();
                    try { Thread.sleep(200); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new CancelException();
                    }
                }

                raf.write(buffer, 0, len);
                segmentInfo.downloadedSize += len;
                listener.onSegmentProgress(segmentInfo.segmentIndex, len);
            }

            // 分段写完
            segmentInfo.completed = true;
            listener.onSegmentCompleted(segmentInfo.segmentIndex);

        } finally {
            closeQuietly(is, raf);
            if (conn != null) conn.disconnect();
        }
    }

    // ==================== 工具 ====================

    private void closeQuietly(AutoCloseable... closeables) {
        for (AutoCloseable c : closeables) {
            if (c != null) {
                try { c.close(); } catch (Exception ignored) { }
            }
        }
    }
}
