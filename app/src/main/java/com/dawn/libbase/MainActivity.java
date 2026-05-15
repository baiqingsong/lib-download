package com.dawn.libbase;

import android.os.Bundle;
import android.util.Log;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.dawn.download.DownloadConfig;
import com.dawn.download.DownloadState;
import com.dawn.download.LDownloadUtil;
import com.dawn.download.SimpleDownloadCallback;

/**
 * LDownloadUtil 使用示例
 * <p>演示多线程分段下载、断点续传、失败重试等核心功能。</p>
 */
public class MainActivity extends AppCompatActivity {

    private static final String TAG      = "DownloadDemo";
    private static final String TEST_URL = "https://speed.hetzner.de/100MB.bin";
    private static final String SAVE_PATH =
            android.os.Environment.getExternalStoragePublicDirectory(
                    android.os.Environment.DIRECTORY_DOWNLOADS) + "/test_100mb.bin";

    private ProgressBar progressBar;
    private TextView    tvStatus;
    private Button      btnStart;
    private Button      btnPause;
    private Button      btnCancel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        progressBar = findViewById(R.id.progressBar);
        tvStatus    = findViewById(R.id.tvStatus);
        btnStart    = findViewById(R.id.btnStart);
        btnPause    = findViewById(R.id.btnPause);
        btnCancel   = findViewById(R.id.btnCancel);

        // 初始化全局配置（Application.onCreate 中调用更合适）
        LDownloadUtil.getInstance().init(new DownloadConfig.Builder()
                .defaultThreadCount(3)       // 3 个线程并行分段下载
                .defaultRetryCount(3)        // 每段失败最多重试 3 次
                .maxConcurrentTasks(3)       // 最多同时 3 个下载任务
                .enableBreakpoint(true)      // 开启断点续传
                .connectTimeout(15_000)
                .readTimeout(30_000)
                .progressIntervalMs(500)     // 进度回调间隔 500ms
                .build());

        btnStart.setOnClickListener(v -> startDownload());
        btnPause.setOnClickListener(v -> {
            DownloadState state = LDownloadUtil.getInstance().getState(TEST_URL);
            if (state == DownloadState.DOWNLOADING) {
                LDownloadUtil.getInstance().pause(TEST_URL);
            } else if (state == DownloadState.PAUSED) {
                // 断点续传
                LDownloadUtil.getInstance().resume(TEST_URL, SAVE_PATH, buildCallback());
            }
        });
        btnCancel.setOnClickListener(v -> LDownloadUtil.getInstance().cancel(TEST_URL));
    }

    private void startDownload() {
        // 完整参数示例：3 线程，最多重试 5 次
        LDownloadUtil.getInstance().download(TEST_URL, SAVE_PATH, 3, 5, buildCallback());
    }

    private SimpleDownloadCallback buildCallback() {
        return new SimpleDownloadCallback() {
            @Override
            public void onStart(String url, long totalSize) {
                Log.d(TAG, "开始下载，文件大小: " + totalSize + " bytes");
                tvStatus.setText("开始下载...");
                progressBar.setProgress(0);
            }

            @Override
            public void onProgress(String url, long downloadedSize, long totalSize, int percent) {
                Log.d(TAG, "进度: " + percent + "% (" + downloadedSize + "/" + totalSize + ")");
                if (percent >= 0) progressBar.setProgress(percent);
                tvStatus.setText("下载中 " + percent + "%");
            }

            @Override
            public void onSuccess(String url, String filePath) {
                Log.d(TAG, "下载完成: " + filePath);
                tvStatus.setText("完成: " + filePath);
                progressBar.setProgress(100);
            }

            @Override
            public void onFailure(String url, int errorCode, String errorMessage) {
                Log.e(TAG, "下载失败 [" + errorCode + "]: " + errorMessage);
                tvStatus.setText("失败: " + errorMessage);
            }

            @Override
            public void onPause(String url) {
                Log.d(TAG, "已暂停，支持断点续传");
                tvStatus.setText("已暂停（点击恢复继续下载）");
            }

            @Override
            public void onCancel(String url) {
                Log.d(TAG, "已取消");
                tvStatus.setText("已取消");
                progressBar.setProgress(0);
            }

            @Override
            public void onRetry(String url, int retryIndex, int maxRetry) {
                Log.w(TAG, "重试 " + retryIndex + "/" + maxRetry);
                tvStatus.setText("重试中 " + retryIndex + "/" + maxRetry + "...");
            }
        };
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 暂停所有下载（不取消，保留断点数据）
        LDownloadUtil.getInstance().pauseAll();
    }
}
