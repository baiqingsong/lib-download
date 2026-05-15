package com.dawn.download;

/**
 * 下载回调适配器
 * <p>
 * 已提供所有方法的空实现，使用时只需覆写关心的方法，避免实现不必要的方法。
 * </p>
 *
 * <pre>
 * LDownloadUtil.getInstance().download(url, savePath, new SimpleDownloadCallback() {
 *     {@literal @}Override
 *     public void onProgress(String url, long downloadedSize, long totalSize, int percent) {
 *         progressBar.setProgress(percent);
 *     }
 *
 *     {@literal @}Override
 *     public void onSuccess(String url, String filePath) {
 *         Toast.makeText(ctx, "下载完成: " + filePath, Toast.LENGTH_SHORT).show();
 *     }
 *
 *     {@literal @}Override
 *     public void onFailure(String url, int errorCode, String errorMessage) {
 *         Toast.makeText(ctx, "下载失败: " + errorMessage, Toast.LENGTH_SHORT).show();
 *     }
 * });
 * </pre>
 *
 * @author dawn
 * @version 1.0
 */
@SuppressWarnings("unused")
public abstract class SimpleDownloadCallback implements DownloadCallback {

    @Override
    public void onStart(String url, long totalSize) {
    }

    @Override
    public void onProgress(String url, long downloadedSize, long totalSize, int percent) {
    }

    @Override
    public void onPause(String url) {
    }

    @Override
    public void onCancel(String url) {
    }

    @Override
    public void onRetry(String url, int retryIndex, int maxRetry) {
    }
}
