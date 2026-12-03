# 05 · 踩坑史（17 个真实故障与修复）

按出现顺序排列。每条包含：**症状 → 根因 → 修法 → 验证**。
这份清单能覆盖该项目 90% 的重复问题。

---

## 1. 装上就闪退（假相机 ID）

**症状**：点开 App 立即崩溃，`RecordingParams` 相关 NPE。

**根因**：用字符串 `"uvc"` 作为 camera id 传给 `Capability` 构造函数，其内部调用
`CameraManager.getCameraCharacteristics("uvc")` 抛 `IllegalArgumentException`。

**修法**：构造 `UvcCapability` 时传**真实存在的** camera id：

```java
String realId = manager.getCameraIdList()[0];
```

---

## 2. 点击画面崩溃（私有方法找不到）

**症状**：点击预览画面调整缩放时崩溃，日志 `NoSuchMethodException: setPreviewSize`。

**根因**：`setPreviewSize` 定义在父类且为 `private`，`getDeclaredMethod` 在子类上找不到。

**修法**：沿继承链向上查找：

```java
Class<?> c = obj.getClass();
while (c != null) {
    try { return c.getDeclaredMethod(name, params); }
    catch (NoSuchMethodException e) { c = c.getSuperclass(); }
}
```

**验证**：diag 出现 `sony setPreviewSize applied 1920x1080`。

---

## 3. 录像颜色错乱 / 斜向撕裂

**症状**：录制文件是绿色或斜条纹。

**根因**：`UVCCamera.PIXEL_FORMAT_YUV = 1` 返回**裸 YUYV**（2 B/px），却被当作 NV21（1.5 B/px）使用。

**修法**：`setFrameCallback(dispatcher, UVCCamera.PIXEL_FORMAT_NV21 /* = 5 */)`。

**验证**：帧大小 = `w*h*3/2`（1080p 即 3,110,400）。

---

## 4. 画面斜叠（分辨率对齐）

**症状**：图像像被斜着切断后错位拼接。

**根因**：把 1920×1080 按 16 对齐成 1920×1072，导致行跨距与实际不符。

**修法**：使用采集卡实际协商的分辨率，不做对齐。

---

## 5. 红蓝互换

**症状**：画面偏红或偏蓝。

**根因**：native 输出的 NV21 是 U、V 顺序，又被额外交换了一次。

**修法**：直接按原生顺序拷贝，**不要**交换。

---

## 6. 停止按钮没反应

**症状**：点红色方块无法停止录制，必须杀进程。

**根因**：索尼录制状态机在 `message 4`（停止请求）时要求 `mMinDurationReached == true`，
该标志只在收到 `RecordController.Listener.onMinDurationReached()` 后置真。

**修法**：录制开始 1 秒后主动回调：

```java
notifyMinDuration(listener);   // 反射调用 onMinDurationReached
```

**验证**：录制 1 秒后停止按钮变可用。

---

## 7. 停止后黑屏

**症状**：停止录制后画面不再回来。

**根因**：索尼 `MonitorProFragment$4.doOpenCamera()` 里有 `if (cameraId != null)` 门控，
UVC 模式下 cameraId 恒为 null，直接跳过重开。

**修法**：去掉该判断（补丁 P4），并配合 4 次 600 ms 重试。

---

## 8. 网格线 / 框线不显示

**症状**：设置里开了网格线，画面没有。

**根因**：`onCameraOpened()` 内部调用 `setOverlayInfo()` 时读取 `mSurfaceInfo.previewSize`，
其为 null 导致抛异常，后续 `mLayoutChecker.postLayoutFixed()` 未执行。

**修法**：注入状态前先反射设置：

```java
mSurfaceInfo.previewSize = new Size(w, h);
mSurfaceInfo.zoomPreviewSize = new Size(w, h);
```

---

## 9. 波形/伪色报 `BufferOverflowException`

**症状**：打开波形后 diag 出现 `feed err: java.nio.BufferOverflowException`，功能无反应。

**根因**：假设 U/V 是交织（`pixelStride=2`）按行写 `width` 字节，实际布局不同导致越界。

**修法**：按真实布局自适应：

```java
int uPix = p[1].getPixelStride();
if (uPix == 2) { /* 按 rowStride 整行写 */ }
else           { /* 拆成 U/V 两段分别写 */ }
```

**验证**：diag 出现 `plane layout yRow=1920 uRow=1920 uPix=2 vPix=2` 且随后 `first analysis frame fed`。

---

## 10. 录像有音轨但完全静音

**症状**：MP4 里有音频轨道，但播放无声。

**根因**：`MonitorProFragment.startRecording()` 会调用
`mCamera.setNoSignal(!mIsCameraConnected, ...)`。UVC 模式下 `mIsCameraConnected` 恒为 false，
`MicrophoneManagerNoRecord.write()` 走 `pcmBufferMuted`（全零）分支。

**修法**：反射把 `mIsCameraConnected` 置 `true`。

**验证**：diag `NoRecord.write ... noSignal=false`。

---

## 11. 录制瞬间音质变差

**症状**：监听音质良好，一开录就变差，停止后立刻恢复。

**根因**：自建 `AudioRecord` 与索尼的采集同时打开同一个 UAC 设备，系统重新分配输入路由，两条流一起降级。

**修法**：优先使用索尼已有的 PCM（`src=1`），只有在 800 ms 内拿不到有效数据时才启用自建采集（`src=9`）。

---

## 12. 音轨整个缺失（`audio=-1`）

**症状**：`muxer started video=0 audio=-1`，文件无音轨。

**根因**：早期实现里"2.5 秒没 PCM 就把音轨判死"（`setAudioFormat(null)`），录音启动稍慢即中招。

**修法**：删除该超时；改为双格式齐备才 `muxer.start()`。

---

## 13. 有声音但被判定为静音（取址 bug）

**症状**：`tap#1 AudioPlayer.read size=7680` 一直在打印，却始终不占用音源，最后回退到自建采集（音质变差）。

**根因**：索尼的采集循环是 `buf.rewind(); read(buf, size);`，`AudioRecord` 之后 **position 仍是 0**。
用 `position - count` 定位数据起点得到负区间，被夹成空区间 → 判定静音。

**修法**：

```java
static int pcmStart(ByteBuffer buf, int count) {
    int pos = buf.position();
    return pos >= count ? pos - count : 0;      // position 没动 → 数据在 0
}
static int pcmEnd(ByteBuffer buf, int count) {
    int pos = buf.position();
    return pos >= count ? pos : Math.min(count, buf.capacity());
}
```

**验证**：diag `pcm source claimed=1` 且 `first PCM buffer src=1 ... nonzero=...`。

---

## 14. 推流一点就报错

**症状**：点推流弹出"该应用程序无法继续运行"。

**根因**：流式页 `RtmpFragment.createCamera()` **自己 new 了原生 `RtmpCamera2`**，
适配层的 `startStream` 覆盖不生效，落到 pedro 原实现（其编码器从未 prepare）。

**修法**：`RtmpFragment.createCamera` 也改为 `new UvcCamera2(...)`（补丁 P5）。

**验证**：diag 出现 `rtmp connect rtmp://...`。

---

## 15. 推流有码率但接收端黑屏

**症状**：`onNewBitrateRtmp` 每秒刷新，接收端无画面。

**根因**：适配层短路了 `prepareVideo/prepareAudio`，pedro 的 `videoEncoder` 从未配置，
`startStream()` 里 `startEncoders()` 失败。

**修法**：`UvcStreamer` 自建 H.264/AAC 编码器，通过反射把帧喂给 pedro 的 `RtmpClient`
（`sendVideo` / `sendAudio` / `setVideoInfo`）。

**验证**：网页直播间出现画面（本地接收端软件可能不显示预览，属正常）。

---

## 16. 部分中文提示乱码

**症状**：Toast 显示 `UVC 姒"紡鐁氬壒寰◆ USB ...`。

**根因**：源码是正确的 UTF-8，但 `ecj` 默认按平台编码（Windows 中文系统 = GBK）读取，
把中文常量编译成了乱码。

**修法**：编译命令加 `-encoding UTF-8`。

**验证**：Python 直接校验 dex 字节：

```python
assert "UVC 模式".encode("utf-8") in open("dex/classes.dex","rb").read()
```

---

## 17. 必须切后台 4 秒才能恢复画面

**症状**：插卡后黑屏/显示"无输入信号"，把 App 切到后台再回来就正常。

**根因**（最隐蔽的一条）：

```
索尼显示遮罩 → showNoCameraView()
    → surfaceView.setBlackPreview(true)
        → setVisibility(INVISIBLE)      ← SurfaceView 变不可见
            → Surface 被销毁            ← 相机失去输出面 → 帧停止
                → 依赖"收到帧才压制遮罩"的逻辑永远等不到 → 死锁
```

**修法**（三层）：

1. **压制与帧解耦**：看门狗每秒检查，只要设备在插着就强制 `GONE` + `VISIBLE`；
2. **Surface 重建后重绑**：`surfaceCreated` 里若 `mOpened` 则先 `closeCameraOnly()` 再重开；
3. **首帧兜底**：`onFrame` 里首帧到达时再摘一次遮罩。

**验证**：diag 出现 `surface forced visible` / `overlay forced gone`，且不再需要切后台。

---

## 附：其他易错点

| 项 | 说明 |
|---|---|
| `.so` 压缩 | 必须 `ZIP_STORED` + `zipalign -p 4`，否则 Android 11+ `dlopen` 失败 |
| 签名 | v1 关闭、v2/v3 开启，`min-sdk 31` |
| 覆盖安装 | 与原版签名不同，必须先卸载 |
| apktool 临时目录 | Windows 上需 `-Djava.io.tmpdir=./tmp`，否则路径过长报错 |
| 资源重建 | 不要重建 `resources.arsc`，否则索尼文案乱码 |
| 单一音源 | 同一时刻只允许一个 PCM 源占用（`claimSource` 仲裁），否则音频变速 |
