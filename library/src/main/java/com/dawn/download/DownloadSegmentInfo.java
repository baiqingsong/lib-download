package com.dawn.download;

/**
 * 分段下载信息
 * <p>
 * 描述一个分段的字节范围及当前已下载进度，用于多线程分段下载与断点续传。
 * 每个分段对应一个 {@link SegmentDownloadThread}。
 * </p>
 *
 * @author dawn
 * @version 1.0
 */
class DownloadSegmentInfo {

    /** 分段索引（0-based） */
    final int segmentIndex;

    /** 该分段在文件中的起始字节偏移（含） */
    final long startPos;

    /** 该分段在文件中的结束字节偏移（含） */
    final long endPos;

    /** 当前已下载的字节数（相对于 startPos） */
    volatile long downloadedSize;

    /** 是否使用 Range 请求头（服务器支持分段时为 true） */
    final boolean useRange;

    /** 是否已完成 */
    volatile boolean completed;

    DownloadSegmentInfo(int segmentIndex, long startPos, long endPos, boolean useRange) {
        this.segmentIndex   = segmentIndex;
        this.startPos       = startPos;
        this.endPos         = endPos;
        this.useRange       = useRange;
        this.downloadedSize = 0;
        this.completed      = false;
    }

    /**
     * 当前应从哪个字节位置继续下载（用于断点续传）
     */
    long getCurrentPos() {
        return startPos + downloadedSize;
    }

    /**
     * 该分段的总字节数（useRange 为 false 时为 -1，表示未知）
     */
    long getSegmentSize() {
        if (!useRange || endPos < 0) return -1;
        return endPos - startPos + 1;
    }

    /**
     * 该分段是否已经全部下载完毕
     */
    boolean isCompleted() {
        if (completed) return true;
        long size = getSegmentSize();
        return size >= 0 && downloadedSize >= size;
    }

    @Override
    public String toString() {
        return "Segment[" + segmentIndex + "] " + startPos + "-" + endPos
                + " downloaded=" + downloadedSize + " completed=" + isCompleted();
    }
}
