package com.dawn.download;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;

/**
 * 下载管理器
 * <p>
 * 管理所有下载任务，支持：
 * <ul>
 *   <li>并发任务上限（超出时进入等待队列）</li>
 *   <li>按 URL 索引任务</li>
 *   <li>暂停 / 恢复 / 取消单个或全部任务</li>
 * </ul>
 * </p>
 *
 * @author dawn
 * @version 1.0
 */
class DownloadManager {

    private final DownloadConfig config;

    /** 所有已知任务（含已完成、已取消） */
    private final Map<String, DownloadTask> taskMap;

    /** 并发控制信号量 */
    private final Semaphore concurrencySemaphore;

    /** 等待队列（超出并发上限时先入队，信号量释放后再启动） */
    private final LinkedBlockingQueue<PendingTask> pendingQueue;

    /** 等待队列消费线程 */
    private final Thread queueConsumerThread;
    private volatile boolean destroyed = false;

    // ==================== 内部 ====================

    private static class PendingTask {
        final String           url;
        final String           savePath;
        final int              threadCount;
        final int              retryCount;
        final DownloadCallback callback;

        PendingTask(String url, String savePath, int threadCount,
                    int retryCount, DownloadCallback callback) {
            this.url         = url;
            this.savePath    = savePath;
            this.threadCount = threadCount;
            this.retryCount  = retryCount;
            this.callback    = callback;
        }
    }

    // ==================== 构造 ====================

    DownloadManager(DownloadConfig config) {
        this.config               = config;
        this.taskMap              = new ConcurrentHashMap<>();
        this.concurrencySemaphore = new Semaphore(config.getMaxConcurrentTasks(), true);
        this.pendingQueue         = new LinkedBlockingQueue<>();

        // 后台消费等待队列
        queueConsumerThread = new Thread(this::consumeQueue, "DL-QueueConsumer");
        queueConsumerThread.setDaemon(true);
        queueConsumerThread.start();
    }

    // ==================== 对外方法 ====================

    /**
     * 提交一个下载任务
     * <p>若该 URL 已在下载中，则跳过（不重复提交）。</p>
     */
    void download(String url, String savePath, int threadCount,
                  int retryCount, DownloadCallback callback) {
        DownloadTask existing = taskMap.get(url);
        if (existing != null && existing.getState() == DownloadState.DOWNLOADING) {
            return;
        }

        DownloadState existingState = existing != null ? existing.getState() : null;
        if (existingState == DownloadState.COMPLETED) {
            // 已完成：直接回调 onSuccess（可选，此处跳过）
            return;
        }

        PendingTask pt = new PendingTask(url, savePath, threadCount, retryCount, callback);
        try {
            pendingQueue.put(pt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 暂停指定任务 */
    void pause(String url) {
        DownloadTask task = taskMap.get(url);
        if (task != null) task.pause();
    }

    /** 恢复指定任务（断点续传） */
    void resume(String url, String savePath, int threadCount,
                int retryCount, DownloadCallback callback) {
        DownloadTask task = taskMap.get(url);
        if (task != null && task.getState() == DownloadState.PAUSED) {
            // 更新回调（跨 Activity 重建时传入新 callback）
            if (callback != null) task.updateCallback(callback);
            task.resume();
        } else {
            // 不在管理中或状态不对，重新提交
            download(url, savePath, threadCount, retryCount, callback);
        }
    }

    /** 取消指定任务并从管理列表移除 */
    void cancel(String url) {
        DownloadTask task = taskMap.remove(url);
        if (task != null) task.cancel();
    }

    /** 取消全部任务 */
    void cancelAll() {
        for (DownloadTask task : taskMap.values()) {
            task.cancel();
        }
        taskMap.clear();
        pendingQueue.clear();
    }

    /** 暂停全部任务 */
    void pauseAll() {
        for (DownloadTask task : taskMap.values()) {
            task.pause();
        }
        pendingQueue.clear();
    }

    /** 获取指定任务（可能为 null） */
    DownloadTask getTask(String url) {
        return taskMap.get(url);
    }

    /** 获取指定 URL 的下载状态 */
    DownloadState getState(String url) {
        DownloadTask task = taskMap.get(url);
        return task != null ? task.getState() : DownloadState.IDLE;
    }

    /** 获取所有任务（只读视图） */
    Collection<DownloadTask> getAllTasks() {
        return Collections.unmodifiableCollection(taskMap.values());
    }

    /** 销毁管理器，释放所有资源 */
    void destroy() {
        destroyed = true;
        cancelAll();
        queueConsumerThread.interrupt();
    }

    // ==================== 队列消费 ====================

    private void consumeQueue() {
        while (!destroyed) {
            try {
                PendingTask pt = pendingQueue.take();
                if (destroyed) break;

                // 检查是否已在下载
                DownloadTask existing = taskMap.get(pt.url);
                if (existing != null && existing.getState() == DownloadState.DOWNLOADING) {
                    continue;
                }

                // 等待并发信号量
                concurrencySemaphore.acquire();
                if (destroyed) {
                    concurrencySemaphore.release();
                    break;
                }

                // 创建任务并启动，任务完成后释放信号量
                DownloadCallback wrappedCallback = wrapCallback(pt);
                DownloadTask task = new DownloadTask(
                        pt.url, pt.savePath, pt.threadCount, pt.retryCount,
                        config, wrappedCallback);
                taskMap.put(pt.url, task);
                task.start();

            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    /**
     * 包装回调：在 onSuccess / onFailure / onCancel 时释放并发信号量，
     * 以便队列中下一个任务可以启动。
     */
    private DownloadCallback wrapCallback(PendingTask pt) {
        return new DownloadCallback() {
            @Override
            public void onStart(String url, long totalSize) {
                if (pt.callback != null) pt.callback.onStart(url, totalSize);
            }

            @Override
            public void onProgress(String url, long downloadedSize, long totalSize, int percent) {
                if (pt.callback != null) pt.callback.onProgress(url, downloadedSize, totalSize, percent);
            }

            @Override
            public void onSuccess(String url, String filePath) {
                concurrencySemaphore.release();
                if (pt.callback != null) pt.callback.onSuccess(url, filePath);
            }

            @Override
            public void onFailure(String url, int errorCode, String errorMessage) {
                concurrencySemaphore.release();
                if (pt.callback != null) pt.callback.onFailure(url, errorCode, errorMessage);
            }

            @Override
            public void onPause(String url) {
                // 暂停不释放信号量（任务仍占用一个并发槽，方便快速恢复）
                if (pt.callback != null) pt.callback.onPause(url);
            }

            @Override
            public void onCancel(String url) {
                concurrencySemaphore.release();
                if (pt.callback != null) pt.callback.onCancel(url);
            }

            @Override
            public void onRetry(String url, int retryIndex, int maxRetry) {
                if (pt.callback != null) pt.callback.onRetry(url, retryIndex, maxRetry);
            }
        };
    }
}
