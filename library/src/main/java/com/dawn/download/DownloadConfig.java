package com.dawn.download;

/**
 * 下载配置类（Builder 模式）
 * <p>
 * 用于全局配置下载行为，包括超时时间、线程数、重试次数、并发任务上限等。
 * 通过 {@link LDownloadUtil#init(DownloadConfig)} 传入，若不初始化则使用默认值。
 * </p>
 *
 * <pre>
 * DownloadConfig config = new DownloadConfig.Builder()
 *         .connectTimeout(15_000)
 *         .readTimeout(30_000)
 *         .defaultThreadCount(3)
 *         .defaultRetryCount(3)
 *         .maxConcurrentTasks(3)
 *         .enableBreakpoint(true)
 *         .build();
 * LDownloadUtil.getInstance().init(config);
 * </pre>
 *
 * @author dawn
 * @version 1.0
 */
@SuppressWarnings("unused")
public class DownloadConfig {

    /** 默认连接超时（毫秒） */
    public static final int DEFAULT_CONNECT_TIMEOUT = 15_000;
    /** 默认读取超时（毫秒） */
    public static final int DEFAULT_READ_TIMEOUT = 30_000;
    /** 默认下载线程数 */
    public static final int DEFAULT_THREAD_COUNT = 3;
    /** 默认失败重试次数 */
    public static final int DEFAULT_RETRY_COUNT = 3;
    /** 默认缓冲区大小（字节） */
    public static final int DEFAULT_BUFFER_SIZE = 8 * 1024;
    /** 默认最大并发下载任务数 */
    public static final int DEFAULT_MAX_CONCURRENT_TASKS = 3;
    /** 默认是否开启断点续传 */
    public static final boolean DEFAULT_ENABLE_BREAKPOINT = true;
    /** 默认进度回调最小间隔（毫秒），防止回调过于频繁 */
    public static final long DEFAULT_PROGRESS_INTERVAL_MS = 300;

    private final int connectTimeout;
    private final int readTimeout;
    private final int defaultThreadCount;
    private final int defaultRetryCount;
    private final int bufferSize;
    private final int maxConcurrentTasks;
    private final boolean enableBreakpoint;
    private final long progressIntervalMs;

    private DownloadConfig(Builder builder) {
        this.connectTimeout      = builder.connectTimeout;
        this.readTimeout         = builder.readTimeout;
        this.defaultThreadCount  = builder.defaultThreadCount;
        this.defaultRetryCount   = builder.defaultRetryCount;
        this.bufferSize          = builder.bufferSize;
        this.maxConcurrentTasks  = builder.maxConcurrentTasks;
        this.enableBreakpoint    = builder.enableBreakpoint;
        this.progressIntervalMs  = builder.progressIntervalMs;
    }

    /** 连接超时（毫秒） */
    public int getConnectTimeout()     { return connectTimeout; }
    /** 读取超时（毫秒） */
    public int getReadTimeout()        { return readTimeout; }
    /** 默认下载线程数 */
    public int getDefaultThreadCount() { return defaultThreadCount; }
    /** 默认失败重试次数 */
    public int getDefaultRetryCount()  { return defaultRetryCount; }
    /** IO 缓冲区大小（字节） */
    public int getBufferSize()         { return bufferSize; }
    /** 最大并发下载任务数 */
    public int getMaxConcurrentTasks() { return maxConcurrentTasks; }
    /** 是否开启断点续传 */
    public boolean isEnableBreakpoint(){ return enableBreakpoint; }
    /** 进度回调最小时间间隔（毫秒） */
    public long getProgressIntervalMs(){ return progressIntervalMs; }

    // ==================== Builder ====================

    public static class Builder {
        private int connectTimeout     = DEFAULT_CONNECT_TIMEOUT;
        private int readTimeout        = DEFAULT_READ_TIMEOUT;
        private int defaultThreadCount = DEFAULT_THREAD_COUNT;
        private int defaultRetryCount  = DEFAULT_RETRY_COUNT;
        private int bufferSize         = DEFAULT_BUFFER_SIZE;
        private int maxConcurrentTasks = DEFAULT_MAX_CONCURRENT_TASKS;
        private boolean enableBreakpoint = DEFAULT_ENABLE_BREAKPOINT;
        private long progressIntervalMs  = DEFAULT_PROGRESS_INTERVAL_MS;

        /**
         * 连接超时时间
         *
         * @param ms 毫秒，默认 15000
         */
        public Builder connectTimeout(int ms) {
            this.connectTimeout = Math.max(1000, ms);
            return this;
        }

        /**
         * 读取超时时间
         *
         * @param ms 毫秒，默认 30000
         */
        public Builder readTimeout(int ms) {
            this.readTimeout = Math.max(1000, ms);
            return this;
        }

        /**
         * 默认下载线程数（多线程分段下载）
         *
         * @param count 线程数，范围 1~10，默认 3
         */
        public Builder defaultThreadCount(int count) {
            this.defaultThreadCount = Math.min(10, Math.max(1, count));
            return this;
        }

        /**
         * 默认失败重试次数
         *
         * @param count 重试次数，0 表示不重试，默认 3
         */
        public Builder defaultRetryCount(int count) {
            this.defaultRetryCount = Math.max(0, count);
            return this;
        }

        /**
         * IO 缓冲区大小
         *
         * @param size 字节数，最小 1024，默认 8192
         */
        public Builder bufferSize(int size) {
            this.bufferSize = Math.max(1024, size);
            return this;
        }

        /**
         * 最大并发下载任务数
         *
         * @param max 并发数，范围 1~10，默认 3
         */
        public Builder maxConcurrentTasks(int max) {
            this.maxConcurrentTasks = Math.min(10, Math.max(1, max));
            return this;
        }

        /**
         * 是否开启断点续传（持久化分段进度到本地元数据文件）
         *
         * @param enable 默认 true
         */
        public Builder enableBreakpoint(boolean enable) {
            this.enableBreakpoint = enable;
            return this;
        }

        /**
         * 进度回调最小时间间隔，防止 UI 刷新过于频繁
         *
         * @param ms 毫秒，默认 300
         */
        public Builder progressIntervalMs(long ms) {
            this.progressIntervalMs = Math.max(0, ms);
            return this;
        }

        public DownloadConfig build() {
            return new DownloadConfig(this);
        }
    }
}
