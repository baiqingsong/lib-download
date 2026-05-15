package com.dawn.download;

/**
 * 下载回调接口
 * <p>
 * 所有回调均在主线程（UI 线程）执行，可直接更新 UI。
 * 若只关心部分回调，可使用 {@link SimpleDownloadCallback} 适配器。
 * </p>
 *
 * @author dawn
 * @version 1.0
 * @see SimpleDownloadCallback
 */
public interface DownloadCallback {

    /**
     * 下载开始
     *
     * @param url       下载 URL
     * @param totalSize 文件总大小（字节），服务器未返回 Content-Length 时为 -1
     */
    void onStart(String url, long totalSize);

    /**
     * 下载进度更新（按 {@link DownloadConfig#getProgressIntervalMs()} 节流，不会每个 buffer 都触发）
     *
     * @param url            下载 URL
     * @param downloadedSize 已下载字节数
     * @param totalSize      文件总大小（字节），未知时为 -1
     * @param percent        下载百分比 0~100；总大小未知时为 -1
     */
    void onProgress(String url, long downloadedSize, long totalSize, int percent);

    /**
     * 下载成功
     *
     * @param url      下载 URL
     * @param filePath 已保存的本地文件路径
     */
    void onSuccess(String url, String filePath);

    /**
     * 下载失败（已耗尽所有重试次数后触发）
     *
     * @param url          下载 URL
     * @param errorCode    错误码，参见 {@link DownloadTask} 中的 ERROR_* 常量
     * @param errorMessage 错误描述
     */
    void onFailure(String url, int errorCode, String errorMessage);

    /**
     * 下载已暂停（可通过 {@link LDownloadUtil#resume} 断点续传）
     *
     * @param url 下载 URL
     */
    void onPause(String url);

    /**
     * 下载已取消（临时文件已清理）
     *
     * @param url 下载 URL
     */
    void onCancel(String url);

    /**
     * 正在重试通知
     *
     * @param url        下载 URL
     * @param retryIndex 当前重试次数（从 1 开始）
     * @param maxRetry   最大重试次数
     */
    void onRetry(String url, int retryIndex, int maxRetry);
}
