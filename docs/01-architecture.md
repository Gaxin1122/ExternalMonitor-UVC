# 01 · 架构与实现原理

## 1.1 为什么不能"让 Camera2 认识 UVC"

原版应用的全部相机操作都走 Camera2：

```java
// ConnectionController.getCameraId()
// 要求：CameraCharacteristics 里存在索尼私有 vendor key，且 cameraId >= 101
```

三个硬性限制：

| 限制 | 说明 |
|---|---|
| `CameraManager` 是 `final` 类 | 无法继承/代理替换 |
| `getCameraIdList()` 来自 Camera HAL | 只有系统能注入设备 |
| `CameraDevice` 由 native 实现 | 无法伪造 |

所以唯一可行路径：**保留索尼 UI，替换它持有相机对象的实现**。

---

## 1.2 适配层结构

```
                   ┌──────────────────────────────┐
   Sony UI ────────►   UvcCamera2 extends RtmpCamera2 │  ← 冒充 pedro 相机对象
                   └──────────────┬───────────────┘
                                  │ 覆盖 8 个方法
        ┌─────────────────────────┼──────────────────────────┐
        ▼                         ▼                          ▼
  prepareVideo/prepareAudio   startRecord/stopRecord    startStream/stopStream
  （返回 true，不建 pedro     （转 UvcRecorder）        （转 UvcStreamer）
    自己的编码器）
                                  │
                                  ▼
                   ┌──────────────────────────────┐
                   │      UvcPreviewBridge         │  ← 生命周期与数据总线
                   │  USBMonitor / UVCCamera       │
                   │  帧分发 → 三个消费者           │
                   │  反射注入 Sony 状态            │
                   └──────────────────────────────┘
```

### UvcCamera2 覆盖的方法

| 方法 | 原实现 | 我们的实现 |
|---|---|---|
| `prepareVideo(...)` | 配置 pedro `VideoEncoder` | 直接返回 `true` |
| `prepareAudio(...)` | 配置 pedro `AudioEncoder` | 记下参数，返回 `true` |
| `startRecord(fd, listener)` | pedro 编码 + `MediaMuxer` | `UvcRecorder.start(fd, listener)` |
| `stopRecord()` | pedro 停止 | `UvcRecorder.stop()` |
| `isRecording()` | pedro 状态 | `UvcRecorder.isRecording()` |
| `startStream(url)` | pedro `RtmpClient` | `UvcStreamer.start(url, checker, w, h)` |
| `stopStream()` | pedro 断开 | `UvcStreamer.stop()` |
| `isStreaming()` | pedro 状态 | `UvcStreamer.isStreaming()` |
| `setNoSignal(...)` | 画"无信号" | 空实现（避免遮罩） |
| `setCustomParams(...)` | GL 参数 | 空实现 |
| `setCameraAudioRestriction(...)` | 相机音频限制 | 空实现 |
| `startPreview(facing)` | Camera2 预览 | 空实现（我们自己开预览） |
| `stopPreview()` | 关相机 | `UvcRecorder.stop()` + `pausePreview()` |

### UvcCapability 的作用

索尼的 `RecordingParams` 依赖 `Capability` 提供分辨率/帧率/色彩空间。原实现会查 `CameraCharacteristics`，对假相机 ID 会抛 `IllegalArgumentException`。

`UvcCapability extends Capability`，覆盖：

```java
getPreviewSize() / getRecordingSize() / getStreamingSize()   → 固定 1080p
getPreviewFps() / getRecordingFps() / getStreamingFps()      → Range(30,30)
getRecommendDataSpace() / getAvailableManualDataSpaceList()  → null
```

构造时的 `CameraManager` 必须传**真实存在的** camera id（`getCameraIdList()[0]`），否则父类构造函数抛异常。

---

## 1.3 完整时序

### 1.3.1 启动预览

```
Sony MonitorProFragment.openCamera()
        │ 相机为 null（Camera2 没有外接设备）
        ▼
UvcPreviewBridge.tryStart(activity, view, fragment)
        │ 绑定 Activity/Fragment/SurfaceView，建 USBMonitor
        ▼
ensurePreview()
        ├─ findDevice() == null → showNoCameraView()（索尼原生提示画面）+ Toast
        └─ 有设备
             ├─ 无权限 → requestPermission()（系统弹窗）
             └─ 有权限 → openDevice() → mMonitor.openDevice()
                        → doOpen()（UI 线程）
                        → pickSize() 选 1080p/720p/480p
                        → mCamera.setPreviewSize(w, h, FRAME_FORMAT_MJPEG)
                        → startPreviewNow()
                             → waitSurfaceAndStart()（Surface 有效才继续，最多 20×50ms）
                             → setPreviewDisplay(holder)
                             → startPreview()
                             → setFrameCallback(dispatcher, PIXEL_FORMAT_NV21)
                             → applySonyCameraState()
                             → setupAnalysisFeed()
```

### 1.3.2 状态注入 `applySonyCameraState()`

索尼界面不知道自己连的是什么，需要伪造：

| 字段/方法 | 值 | 作用 |
|---|---|---|
| `mCameraKind` | `ConnectionController.CameraKind.UVC` | 决定 UI 文案与录制参数分支 |
| `mCapability` | `new UvcCapability(...)` | 供 `RecordingParams` 查询能力 |
| `mSurfaceInfo.previewSize` | 实际分辨率 | 网格线/框线的布局依据（为 null 会抛异常） |
| `mSurfaceInfo.zoomPreviewSize` | 同上 | 缩放指示器 |
| `mSurfaceInfo.previewFps` | `Range(30,30)` | 录制/推流帧率 |
| `mIsCameraConnected` | `true` | **关键**：否则 `setNoSignal(true)` 会把音频静音、并弹出遮罩 |
| `onCameraOpened("uvc")` | 反射调用 | 触发索尼的相机打开回调 |
| `onOpenCameraCompleted()` | 反射调用 | 触发界面就绪 |

### 1.3.3 帧分发

```java
mCamera.setFrameCallback(mFrameDispatcher, PIXEL_FORMAT_NV21);
```

`PIXEL_FORMAT_NV21 = 5` 表示由 native 层把 MJPEG/YUYV 转成 NV21（1.5 B/px）。
若用 `PIXEL_FORMAT_YUV = 1`，拿到的是裸 YUYV（2 B/px），尺寸与布局都不同——这是早期颜色错乱的根因。

```java
onFrame(ByteBuffer frame) {
    mLastFrameMs = now();                       // 喂狗
    if (!mOverlayCleared) { setNoCameraUi(false); }   // 首帧摘遮罩
    UvcRecorder.onFrame(frame.duplicate());     // ① 录像
    if (UvcStreamer.isStreaming())
        UvcStreamer.onFrame(frame.duplicate()); // ② 推流
    feedAnalysis(frame.duplicate());            // ③ 分析
}
```

### 1.3.4 分析帧注入

索尼的分析管线（波形/伪色/斑马线）从 `mImageReaderController` 的 `Surface` 取 YUV。

```java
ImageReader reader = mImageReaderController.getImageReader();   // 反射取得
ImageWriter writer = ImageWriter.newInstance(reader.getSurface(), 2);
```

每帧把 NV21 拆成 Y/U/V 三平面写入：

```java
Image.Plane[] p = image.getPlanes();
int yRow = p[0].getRowStride();      // 通常 = width
int uRow = p[1].getRowStride();
int uPix = p[1].getPixelStride();    // 实测 2（UV 交织）
```

**必须按真实 stride 填充**，否则越界（`BufferOverflowException`）或花屏。

### 1.3.5 录像

```
UvcRecorder.start(fd, listener)
    ├─ MediaCodec H.264（COLOR_FormatYUV420SemiPlanar，1080p，8 Mbps，30fps）
    ├─ MediaCodec AAC（48 kHz / 立体声 / 32~256 kbps，随设置）
    ├─ MediaMuxer(fd, MUXER_OUTPUT_MPEG_4)
    └─ 等 videoFormat + audioFormat 齐备 → muxer.start()
```

音源优先级（`claimSource` 仲裁）：

| 源 | 来源 | 优先级 |
|---|---|---|
| `src=1` | 索尼 `AudioPlayer$AudioThread` 的 `AudioRecord` 缓冲 | **首选**（与监听同一份数据） |
| `src=2` | `Camera2Base.inputPCMData`（编码器入口） | 备用 |
| `src=9` | 自建 `AudioRecord`（UAC） | 兜底：800 ms 内 `src=1` 无有效数据才启用 |

### 1.3.6 推流

```
UvcStreamer.start(url, checker, w, h)
    ├─ 反射 new RtmpClient(checkerProxy)
    ├─ setVideoResolution / setFps / setAudioInfo / setOnlyVideo
    ├─ connect(url)                       ← 异步
    ├─ MediaCodec H.264 + AAC
    └─ 编码输出 → sendVideo / sendAudio；SPS/PPS → setVideoInfo
```

用动态代理包住索尼的 `ConnectCheckerRtmp`，回调先写 diag 再转发，UI 状态照常更新。

---

## 1.4 生命周期与自愈

### 1.4.1 Surface 生命周期

```java
surfaceCreated(holder) {
    if (mOpened) closeCameraOnly();   // 旧 Surface 已销毁，必须重新绑定
    ensurePreview();
}
surfaceDestroyed(holder) { closeCameraOnly(); }
```

### 1.4.2 看门狗（每秒）

```java
tickWatchdog() {
    if (isUvcAttached()) enforcePreviewVisible();   // 与帧无关，先保 Surface 可用
    if (!mOpened || mCamera == null || mStarting) return;
    if (idle > 2500ms && attempts < 6) { closeCameraOnly(); ensurePreview(); }
}
```

### 1.4.3 遮罩压制 `enforcePreviewVisible()`

```java
mNoCameraView.setVisibility(GONE);       // 摘掉"无输入信号"遮罩
surfaceView.setVisibility(VISIBLE);      // 撤销 setBlackPreview(true)
```

**为什么必须与帧解耦**：索尼弹遮罩时会把 `SurfaceView` 设为 `INVISIBLE`，这会**销毁 Surface**，导致相机断流；如果压制依赖"收到帧"，就永远等不到——形成死锁（表现为"必须切后台再回来才恢复"）。

---

## 1.5 与 Sony 状态机的交互

| 索尼状态 | 触发条件 | 我们的应对 |
|---|---|---|
| 相机打开 | `onCameraOpened` | 反射调用，注入 UVC 状态 |
| 相机断开 | `onExtCameraDisconnected` | 不触发（无 Camera2 事件），由 USB 断开 + 看门狗接管 |
| 录制 UI | `RecordingStateMachine` | `notifyMinDuration()` 解锁停止按钮 |
| 无信号遮罩 | `setNoSignal(true)` | `UvcCamera2` 空实现 + `enforcePreviewVisible()` 压制 |
