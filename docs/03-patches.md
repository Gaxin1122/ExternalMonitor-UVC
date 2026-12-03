# 03 · 补丁清单

> **权威来源是 [`patches/manifest.json`](../patches/manifest.json)**：14 个文件、21 处行级替换、2 个新增类，
> 每处都带最终文件 sha256。本文档是人类可读的说明与设计意图；实际执行请用 `python patches/apply.py dec`。

补丁总数：**14 个修改文件 + 2 个新增文件**。

| 类别 | 文件数 |
|---|---|
| Sony 应用 | 8 |
| pedro 录制框架 | 4 |
| 新增 smali 类 | 2 |

---

## 总览

| # | 文件 | 改动 | 目的 |
|---|---|---|---|
| P1 | `MonitorProFragmentBase.smali` | `openCamera()` 空分支插入 `tryStart` | 注入预览入口 |
| P2 | `MonitorProFragment.smali` | `createCamera` 返回 `UvcCamera2` | 接管相机 |
| P3 | `MonitorProFragment.smali` | `stopRecording()` 首行调 `UvcRecorder.stop()` | 停止录制 |
| P4 | `MonitorProFragment$4.smali` | 去掉 `getCameraId()!=null` 门控 | 停止后可重开画面 |
| P5 | `RtmpFragment.smali` | `createCamera` 返回 `UvcCamera2` | 推流页走适配层 |
| P6 | `MonitorProActivity.smali` | `dispatchTouchEvent` 包 try/catch；`onCreate` 注入上下文 | 防崩溃 + 保存 Activity |
| P7 | `EncodingView.smali` | 构造函数初始化 `mDrawBounds` | 防空指针 |
| P8 | `ZoomController.smali` | `getPreviewSize` 空保护（3 处） | 防点击画面崩溃 |
| P9 | `capability/Capability.smali` | 分辨率数组为空时返回 1920×1080 | 防假相机能力查询崩溃 |
| P10 | `connection/ConnectionController.smali` | `isExternalCamera` 加设备兜底（4 处） | 让索尼接受 UVC 相机 ID |
| P11 | `AudioPlayer$AudioThread.smali` | `read()` 后插 PCM 探针 | 音频源 A（首选） |
| P12 | `Camera2Base.smali` | `inputPCMData` 插探针 | 音频源 B |
| P13 | `MicrophoneManagerNoRecord.smali` | `write()` 插静音状态探针 | 诊断索尼静音 |
| P14 | `MicrophoneManager.smali` / `MicrophoneManagerManual.smali` | PCM 探针（各 1 处） | 覆盖 SYNC 模式 |
| P15 | 新增 `UvcCamera2.smali` | 冒充 pedro 相机 | 接管 13 个方法 |
| P16 | 新增 `UvcCapability.smali` | 冒充 Camera2 能力 | 供 `RecordingParams` 查询 |

> `ConnectionController` 与 `Capability` 两处最容易漏：前者决定索尼是否认这个相机，
> 后者决定查询能力时会不会崩。二者都不改会表现为"装上就闪退"。

---

## 关键补丁细节

### P1 · 预览入口

`MonitorProFragmentBase.openCamera()` 在找不到 Camera2 相机时走空分支，这里改为调用桥接层：

```smali
invoke-virtual {p0}, Landroidx/fragment/app/Fragment;->getActivity()Landroidx/fragment/app/FragmentActivity;
move-result-object v3
invoke-virtual {p0}, Landroidx/fragment/app/Fragment;->getView()Landroid/view/View;
move-result-object v4
invoke-static {v3, v4, p0}, Lcom/sonymobile/extmonitorapp/uvc/UvcPreviewBridge;->tryStart(Landroid/app/Activity;Landroid/view/View;Ljava/lang/Object;)Z
move-result v5
```

`tryStart(Activity, View, Object)` 返回 `boolean`（是否接管）；第三个参数用 `Object` 以避开 Fragment 类型依赖。

### P2 / P5 · 相机对象替换

```smali
new-instance v0, Lcom/sonymobile/extmonitorapp/uvc/UvcCamera2;
invoke-direct {v0, p1, v1}, Lcom/sonymobile/extmonitorapp/uvc/UvcCamera2;-><init>(Landroid/view/SurfaceView;Lcom/pedro/rtmp/utils/ConnectCheckerRtmp;)V
```

字段 `mCamera` 类型仍是 `RtmpCamera2`，`UvcCamera2` 为其子类，无需改字段签名。

**P5 是最容易漏的一处**：只改 `MonitorProFragment` 时，推流页仍用原生 `RtmpCamera2`，
表现为"点推流立刻报错，且 diag 里没有任何 `rtmp ...` 日志"。

### P4 · 去掉相机 ID 门控

索尼在停止录制后会检查 `getCameraId() != null` 才重开预览。UVC 模式下该值恒为 null，
所以必须删掉这个判断，否则"停止后黑屏、必须切后台"。

### P9 / P10 · 让索尼接受不存在的相机

`ConnectionController.isExternalCamera(id)` 原本只查 Camera2 特征；UVC 的假 id 不在列表里。
补丁增加一层兜底：特征查询失败时返回 true（视为外接设备），并包 try/catch 避免抛异常。

`Capability` 里对 `Size[]` 的空判断同理——假相机查询可能返回空数组。

### P11–P14 · 音频探针

四个探针统一调用 `UvcRecorder` 的静态方法：

| 探针 | 调用 | 源编号 |
|---|---|---|
| `AudioPlayer$AudioThread` | `onPcmBufferPlayer(ByteBuffer,int)` | `src=1`（首选） |
| `Camera2Base.inputPCMData` | `onCamera2Pcm(byte[],int,int)` | `src=2` |
| `MicrophoneManagerNoRecord.write` | `probeNoRecord(boolean,boolean,int)` | 仅诊断 |
| `MicrophoneManager`/`Manual` | `onPcmArray` / `onPcmBufferManual` | `src=4/5` |

`UvcRecorder` 内部按"首个携带有效信号的源"仲裁，避免同一时刻多源灌音导致变速。

### P15 · UvcCamera2

覆盖 13 个方法，全部转发到 `UvcRecorder` / `UvcStreamer` / 空实现。完整源码见
[`src/UvcCamera2.smali`](../src/UvcCamera2.smali)。

### P16 · UvcCapability

构造函数签名：

```smali
(Context, CameraManager, String cameraId, int, int, int)
```

**`cameraId` 必须是真实存在的 id**（`getCameraIdList()[0]`），传假 id 会让父类构造函数抛
`IllegalArgumentException`，表现为启动闪退。

---

## 执行方式

```bash
apktool d -r -f -o dec orig.apk
python patches/apply.py dec
apktool b -o unsigned.apk dec
```

脚本会逐文件校验 sha256；任何一处不匹配都会明确报错，不会静默产出错误包。

## 核对

```bash
python patches/apply.py dec --verify
# OK: 14 files patched, 2 files created, all hashes verified.
```
