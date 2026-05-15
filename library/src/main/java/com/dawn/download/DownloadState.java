package com.dawn.download;

/**
 * 下载任务状态枚举
 *
 * @author dawn
 * @version 1.0
 */
public enum DownloadState {

    /** 空闲/未开始 */
    IDLE,

    /** 等待中（在并发限制队列中等待执行） */
    WAITING,

    /** 下载中 */
    DOWNLOADING,

    /** 已暂停（支持断点续传） */
    PAUSED,

    /** 下载完成 */
    COMPLETED,

    /** 下载失败（已耗尽重试次数） */
    FAILED,

    /** 已取消（临时文件已清理） */
    CANCELLED
}
