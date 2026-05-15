package com.dawn.download;

import java.util.Collection;

/**
 * 下载工具类（对外唯一入口，单例）
 * <p>
 * 封装文件多线程分段下载能力，主要特性：
 * <ul>
 *   <li><b>多线程分段下载</b>：服务器支持 Range 时，自动切分 N 段并行下载，充分利用带宽</li>
 *   <li><b>断点续传</b>：暂停后再次 resume 时，从上次位置继续（跨进程持久化到 .download 元数据文件）</li>
 *   <li><b>失败重试</b>：每个分段独立重试，采用指数退避策略（1s / 2s / 4s / 8s …）</li>
 *   <li><b>并发控制</b>：同时下载任务数不超过 {@link DownloadConfig#getMaxConcurrentTasks()}，超出时进入等待队列</li>
 *   <li><b>进度节流</b>：回调间隔不低于 {@link DownloadConfig#getProgressIntervalMs()}，防止 UI 卡顿</li>
 *   <li><b>全部回调在主线程</b>：可直接操作 UI</li>
 * </ul>
 * </p>
 *
 * <p><b>所需权限（在 App 的 AndroidManifest.xml 中声明）：</b></p>
 * <pre>
 * &lt;uses-permission android:name="android.permission.INTERNET" /&gt;
 * &lt;uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE"
 *     android:maxSdkVersion="28" /&gt;
 * </pre>
 *
 * <p><b>基础用法：</b></p>
 * <pre>
 * // 可选：自定义配置（建议在 Application.onCreate() 中调用一次）
 * LDownloadUtil.getInstance().init(new DownloadConfig.Builder()
 *         .defaultThreadCount(3)
 *         .defaultRetryCount(3)
 *         .maxConcurrentTasks(3)
 *         .enableBreakpoint(true)
 *         .build());
 *
 * // 开始下载
 * LDownloadUtil.getInstance().download(
 *         "https://example.com/file.apk",
 *         "/sdcard/Download/file.apk",
 *         new SimpleDownloadCallback() {
 *             {@literal @}Override
 *             public void onProgress(String url, long downloaded, long total, int percent) {
 *                 progressBar.setProgress(percent);
 *             }
 *             {@literal @}Override
 *             public void onSuccess(String url, String filePath) {
 *                 Toast.makeText(ctx, "完成: " + filePath, Toast.LENGTH_SHORT).show();
 *             }
 *             {@literal @}Override
 *             public void onFailure(String url, int errorCode, String msg) {
 *                 Toast.makeText(ctx, "失败: " + msg, Toast.LENGTH_SHORT).show();
 *             }
 *         });
 *
 * // 暂停 / 恢复 / 取消
 * LDownloadUtil.getInstance().pause("https://example.com/file.apk");
 * LDownloadUtil.getInstance().resume("https://example.com/file.apk",
 *         "/sdcard/Download/file.apk", callback);
 * LDownloadUtil.getInstance().cancel("https://example.com/file.apk");
 * </pre>
 *
 * @author dawn
 * @version 1.0
 */
@SuppressWarnings("unused")
public class LDownloadUtil {

    private static volatile LDownloadUtil instance;

    private DownloadConfig  config;
    private DownloadManager manager;

    // ==================== 单例 ====================

    private LDownloadUtil() {
        config  = new DownloadConfig.Builder().build();
        manager = new DownloadManager(config);
    }

    public static LDownloadUtil getInstance() {
        if (instance == null) {
            synchronized (LDownloadUtil.class) {
                if (instance == null) {
                    instance = new LDownloadUtil();
                }
            }
        }
        return instance;
    }

    // ==================== 初始化 ====================

    /**
     * 初始化全局下载配置（建议在 Application.onCreate() 中调用）
     * <p>重复调用会重置管理器，已有任务将被取消。</p>
     *
     * @param config 配置，传 null 时使用默认配置
     */
    public void init(DownloadConfig config) {
        manager.destroy();
        this.config  = (config != null) ? config : new DownloadConfig.Builder().build();
        this.manager = new DownloadManager(this.config);
    }

    /**
     * 获取当前生效的下载配置
     */
    public DownloadConfig getConfig() {
        return config;
    }

    // ==================== 下载 ====================

    /**
     * 开始下载（使用全局默认线程数和重试次数）
     *
     * @param url      下载 URL
     * @param savePath 本地保存路径（含文件名），父目录不存在时会自动创建
     * @param callback 下载回调，可传 {@link SimpleDownloadCallback} 只覆写关心的方法
     */
    public void download(String url, String savePath, DownloadCallback callback) {
        download(url, savePath,
                config.getDefaultThreadCount(),
                config.getDefaultRetryCount(),
                callback);
    }

    /**
     * 开始下载（自定义线程数，使用全局默认重试次数）
     *
     * @param url         下载 URL
     * @param savePath    本地保存路径
     * @param threadCount 下载线程数（1~10），服务器不支持 Range 时自动降为 1
     * @param callback    下载回调
     */
    public void download(String url, String savePath, int threadCount, DownloadCallback callback) {
        download(url, savePath, threadCount, config.getDefaultRetryCount(), callback);
    }

    /**
     * 开始下载（完整参数）
     *
     * @param url         下载 URL
     * @param savePath    本地保存路径（含文件名）
     * @param threadCount 下载线程数（1~10），服务器不支持 Range 时自动降为 1
     * @param retryCount  单个分段失败重试次数（0 表示不重试）
     * @param callback    下载回调
     */
    public void download(String url, String savePath,
                         int threadCount, int retryCount,
                         DownloadCallback callback) {
        if (isBlank(url)) {
            if (callback != null) callback.onFailure(url, DownloadTask.ERROR_INVALID_URL, "URL 不能为空");
            return;
        }
        if (isBlank(savePath)) {
            if (callback != null) callback.onFailure(url, DownloadTask.ERROR_IO, "保存路径不能为空");
            return;
        }
        manager.download(url, savePath, threadCount, retryCount, callback);
    }

    // ==================== 暂停 / 恢复 / 取消 ====================

    /**
     * 暂停指定任务（断点信息会持久化到本地，支持跨进程恢复）
     *
     * @param url 下载 URL
     */
    public void pause(String url) {
        if (isBlank(url)) return;
        manager.pause(url);
    }

    /**
     * 暂停所有正在下载的任务
     */
    public void pauseAll() {
        manager.pauseAll();
    }

    /**
     * 恢复指定任务（断点续传，使用全局默认参数）
     *
     * @param url      下载 URL
     * @param savePath 保存路径（与原始 download 调用一致）
     * @param callback 下载回调
     */
    public void resume(String url, String savePath, DownloadCallback callback) {
        resume(url, savePath,
                config.getDefaultThreadCount(),
                config.getDefaultRetryCount(),
                callback);
    }

    /**
     * 恢复指定任务（断点续传，完整参数）
     *
     * @param url         下载 URL
     * @param savePath    保存路径
     * @param threadCount 线程数
     * @param retryCount  重试次数
     * @param callback    下载回调
     */
    public void resume(String url, String savePath,
                       int threadCount, int retryCount,
                       DownloadCallback callback) {
        if (isBlank(url)) return;
        manager.resume(url, savePath, threadCount, retryCount, callback);
    }

    /**
     * 取消指定任务（临时文件和断点元数据会被清理）
     *
     * @param url 下载 URL
     */
    public void cancel(String url) {
        if (isBlank(url)) return;
        manager.cancel(url);
    }

    /**
     * 取消所有任务
     */
    public void cancelAll() {
        manager.cancelAll();
    }

    // ==================== 状态查询 ====================

    /**
     * 获取任务当前状态
     *
     * @param url 下载 URL
     * @return 状态枚举；任务不存在时返回 {@link DownloadState#IDLE}
     */
    public DownloadState getState(String url) {
        if (isBlank(url)) return DownloadState.IDLE;
        return manager.getState(url);
    }

    /**
     * 是否正在下载
     *
     * @param url 下载 URL
     * @return true = 正在下载
     */
    public boolean isDownloading(String url) {
        return getState(url) == DownloadState.DOWNLOADING;
    }

    /**
     * 是否已下载完成
     *
     * @param url 下载 URL
     * @return true = 已完成
     */
    public boolean isCompleted(String url) {
        return getState(url) == DownloadState.COMPLETED;
    }

    /**
     * 获取已下载字节数
     *
     * @param url 下载 URL
     * @return 已下载字节数；任务不存在时返回 0
     */
    public long getDownloadedSize(String url) {
        if (isBlank(url)) return 0;
        DownloadTask task = manager.getTask(url);
        return task != null ? task.getDownloadedSize() : 0;
    }

    /**
     * 获取文件总大小
     *
     * @param url 下载 URL
     * @return 文件总字节数；未知或任务不存在时返回 -1
     */
    public long getTotalSize(String url) {
        if (isBlank(url)) return -1;
        DownloadTask task = manager.getTask(url);
        return task != null ? task.getTotalSize() : -1;
    }

    /**
     * 获取下载进度百分比
     *
     * @param url 下载 URL
     * @return 0~100；文件大小未知或任务不存在时返回 -1
     */
    public int getPercent(String url) {
        long total = getTotalSize(url);
        if (total <= 0) return -1;
        long downloaded = getDownloadedSize(url);
        return (int) (downloaded * 100L / total);
    }

    /**
     * 获取所有受管理的下载任务
     */
    public Collection<DownloadTask> getAllTasks() {
        return manager.getAllTasks();
    }

    // ==================== 生命周期 ====================

    /**
     * 销毁，释放所有资源（建议在 Application.onTerminate() 中调用）
     * <p>调用后单例将被重置，下次 {@link #getInstance()} 会重新初始化。</p>
     */
    public void destroy() {
        manager.destroy();
        instance = null;
    }

    // ==================== 工具 ====================

    private static boolean isBlank(String str) {
        return str == null || str.trim().isEmpty();
    }
}
