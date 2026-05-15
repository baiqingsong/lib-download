# lib-download

Android 文件下载封装库，支持多线程分段下载、断点续传、失败重试、并发控制等。

## 引用

Step 1. Add the JitPack repository to your build file

```groovy
allprojects {
    repositories {
        maven { url 'https://jitpack.io' }
    }
}
```

Step 2. Add the dependency

```groovy
dependencies {
    implementation 'com.github.baiqingsong:lib-download:Tag'
}
```

## 权限

在 App 的 `AndroidManifest.xml` 中声明：

```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission
    android:name="android.permission.WRITE_EXTERNAL_STORAGE"
    android:maxSdkVersion="28" />
```

## 特性

- **多线程分段下载**：服务器支持 `Range` 时，自动切分 N 段并行下载，充分利用带宽
- **断点续传**：暂停后再次 resume，从上次位置继续（跨进程持久化到 `.download` 元数据文件）
- **失败重试**：每个分段独立重试，指数退避策略（1s → 2s → 4s → 8s）
- **并发控制**：同时下载任务数不超过配置上限，超出时进入等待队列
- **进度节流**：回调间隔可配置，防止 UI 卡顿
- **回调在主线程**：所有回调均在 UI 线程执行，可直接操作 View

## 快速使用

```java
// 1. 初始化配置（建议在 Application.onCreate() 中调用，不调用则使用默认值）
LDownloadUtil.getInstance().init(new DownloadConfig.Builder()
        .defaultThreadCount(3)       // 分段下载线程数，默认 3
        .defaultRetryCount(3)        // 每段失败重试次数，默认 3
        .maxConcurrentTasks(3)       // 最大并发任务数，默认 3
        .enableBreakpoint(true)      // 开启断点续传，默认 true
        .connectTimeout(15_000)      // 连接超时（毫秒），默认 15000
        .readTimeout(30_000)         // 读取超时（毫秒），默认 30000
        .progressIntervalMs(300)     // 进度回调最小间隔（毫秒），默认 300
        .build());

// 2. 开始下载（使用默认参数）
LDownloadUtil.getInstance().download(url, savePath, new SimpleDownloadCallback() {
    @Override
    public void onStart(String url, long totalSize) { }

    @Override
    public void onProgress(String url, long downloadedSize, long totalSize, int percent) {
        progressBar.setProgress(percent);
    }

    @Override
    public void onSuccess(String url, String filePath) {
        Toast.makeText(ctx, "完成: " + filePath, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onFailure(String url, int errorCode, String errorMessage) {
        Toast.makeText(ctx, "失败: " + errorMessage, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onRetry(String url, int retryIndex, int maxRetry) { }
});

// 3. 完整参数（自定义线程数和重试次数）
LDownloadUtil.getInstance().download(url, savePath, 3, 5, callback);

// 4. 暂停 / 恢复 / 取消
LDownloadUtil.getInstance().pause(url);
LDownloadUtil.getInstance().resume(url, savePath, callback);   // 断点续传
LDownloadUtil.getInstance().cancel(url);
LDownloadUtil.getInstance().cancelAll();

// 5. 状态查询
DownloadState state   = LDownloadUtil.getInstance().getState(url);
boolean downloading   = LDownloadUtil.getInstance().isDownloading(url);
boolean completed     = LDownloadUtil.getInstance().isCompleted(url);
int percent           = LDownloadUtil.getInstance().getPercent(url);
long downloadedBytes  = LDownloadUtil.getInstance().getDownloadedSize(url);
long totalBytes       = LDownloadUtil.getInstance().getTotalSize(url);
```

## 类说明

| 类 | 说明 |
|----|------|
| `LDownloadUtil` | 对外唯一入口（单例），包含全部 API |
| `DownloadConfig` | 全局配置（Builder 模式） |
| `DownloadCallback` | 完整回调接口 |
| `SimpleDownloadCallback` | 回调适配器，只需覆写关心的方法 |
| `DownloadState` | 任务状态枚举（IDLE / WAITING / DOWNLOADING / PAUSED / COMPLETED / FAILED / CANCELLED） |
| `DownloadTask` | 单任务完整流程封装（内部使用） |
| `DownloadManager` | 多任务管理、并发控制（内部使用） |
| `SegmentDownloadThread` | 分段下载线程（内部使用） |
| `DownloadSegmentInfo` | 分段状态 Bean（内部使用） |

## 错误码

| 常量 | 值 | 含义 |
|------|----|------|
| `DownloadTask.ERROR_UNKNOWN` | -1 | 未知错误 |
| `DownloadTask.ERROR_NETWORK` | 1001 | 网络 / HTTP 错误 |
| `DownloadTask.ERROR_IO` | 1002 | IO 读写错误 |
| `DownloadTask.ERROR_INVALID_URL` | 1003 | 非法 URL |
| `DownloadTask.ERROR_NO_SPACE` | 1004 | 存储空间不足 |

