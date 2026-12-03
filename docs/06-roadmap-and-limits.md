# 06 · 后续路线与已知限制

## 6.1 已知限制

| 限制 | 说明 | 影响 |
|---|---|---|
| 仅 arm64 | 只打包了 `arm64-v8a` 的 `.so` | 32 位机型无法安装 |
| Android 11+ | 签名 `min-sdk 31` | 低版本装不上 |
| 单一采集设备 | `findDevice()` 取第一个 UVC 设备 | 多设备时无法选择 |
| 音频源绑定 UAC | 依赖采集卡提供 UAC 音频接口 | 纯视频采集卡则录音无声 |
| 无数码变焦 | UVC 需走 `UVC_CT_ZOOM_ABS` 控制项 | 界面缩放按钮无效 |
| 无对焦/曝光 | 依赖 Camera2 `CONTROL_AF` 等 | 相关设置无效 |
| 30 fps | 预览/录制/推流均固定 30 | 见 6.2 |
| RTMP 单路 | 不支持同时录制 + 推流（pedro 状态机限制） | 需分时使用 |

---

## 6.2 60fps 可行性

### 现状落点

| 环节 | 位置 | 当前值 |
|---|---|---|
| 预览 | `UvcPreviewBridge` `setPreviewSize(w,h,FRAME_FORMAT_MJPEG)` | 无 fps 参数，默认 30 |
| 预览参数 | `applySonyCameraState()` | `previewFps = Range(30,30)` |
| 能力 | `UvcCapability` | 三个 fps getter 均返回 30 |
| 录制 | `UvcRecorder` | `KEY_FRAME_RATE 30` |
| 推流 | `UvcStreamer` | `setFps(30)` + `KEY_FRAME_RATE 30` |

lib 本身支持指定帧率：

```java
// UVCCamera.java
public void setPreviewSize(int w, int h, int minFps, int maxFps,
                           int frameFormat, float bandwidthFactor)
```

### 设备上限

采集卡多为 **MS2109（USB 2.0）**：

- 1080p 上限 30fps
- 720p60 通常支持
- 1080p60 需 USB3 芯片（MS2130/MS2131）

能力可枚举：

```java
List<Size> list = camera.getSupportedSizeList(UVCCamera.FRAME_FORMAT_MJPEG);
// Size 含 intervals / fps 字段
```

### 带宽

每帧 NV21：1080p ≈ 3.0 MB，720p ≈ 1.35 MB；当前帧分发是 **3 份拷贝**。

| 场景 | 单份 | 合计 |
|---|---|---|
| 1080p30（现状） | 90 MB/s | 270 MB/s |
| 720p60 | 81 MB/s | 243 MB/s |
| 1080p60 | 180 MB/s | 540 MB/s |

### 改造清单

| 优先级 | 内容 |
|---|---|
| P0 | 枚举分辨率×帧率，优选 1080p60 → 720p60 → 回落 1080p30，写 diag |
| P1 | `setPreviewSize(w,h,60,60,FRAME_FORMAT_MJPEG,1.0f)`；`previewFps=Range(60,60)`；`UvcCapability` 返回 60 |
| P2 | 录制 `KEY_FRAME_RATE=60`、码率 `max(16M, w*h*8)` |
| P3 | 推流 `setFps(60)` + 同码率 |
| P4 | 分析链路隔帧（30fps 足够）+ 录制/推流互斥时只喂一个消费者 |
| P5 | 每 2 秒实测帧率，低于目标 80% 自动回落 |

### 结论

| 目标 | 可行性 |
|---|---|
| 1080p60 | ❌ 设备侧不支持 |
| 720p60 预览 | ✅ |
| 720p60 录制 | ✅ 需配合 P4 |
| 720p60 推流 | ⚠️ 平台常限 30 |
| 1080p30 | ✅ 现状兜底 |

---

## 6.3 其他可选增强

### 6.3.1 多 ABI 支持

需要为 `armeabi-v7a` 编译 libuvc / libusb / libjpeg-turbo，并放置到 `lib/armeabi-v7a/`。
工作量主要在 NDK 交叉编译，Java 侧无需改动。

### 6.3.2 UVC 控制项（变焦/曝光/对焦）

`UVCCamera` 暴露了标准 UVC 控制接口：

```java
camera.setZoom(int) / camera.setExposure(int) / camera.setFocus(int)
```

但索尼 UI 的变焦/曝光走 Camera2 语义（`SCALER_CROP_REGION`），需要在桥接层做映射：

- 数码变焦 → `UVC_CT_ZOOM_ABS`（若设备支持）
- 曝光补偿 → `UVC_PU_BRIGHTNESS_CONTROL`
- 对焦 → `UVC_CT_FOCUS_ABSOLUTE_CONTROL`

需要 hook 索尼对应的 UI 回调，属于独立工作量。

### 6.3.3 录制 + 推流并行

pedro 状态机默认互斥。若要并行，需要：

1. 让 `UvcRecorder` 与 `UvcStreamer` 共享同一个编码器输出；
2. 修改 `UvcCamera2.isRecording()/isStreaming()` 的互斥判断；
3. 处理码率竞争（录制 8 Mbps + 推流 8 Mbps 同时存在）。

---

## 6.4 维护建议

| 场景 | 做法 |
|---|---|
| 索尼发布新版本 | 补丁锚点需重新定位；`classes3.dex` 与 `.so` 可复用 |
| 只想改音频参数 | 改 `UvcRecorder.setAudioParams` 即可，无需重新反编译 |
| 想加新分辨率 | 改 `pickSize()` 的优先级列表 |
| 排查现场问题 | 优先看 `uvc_diag.txt`，见 [04-testing.md](04-testing.md) |
