# src · 源码说明

本目录是可编译的最终源码（对应 v32 补丁集）。

> 仓库只提供源码与补丁，不提供 APK；构建方式见 [../docs/02-build.md](../docs/02-build.md)。

## 文件

| 文件 | 语言 | 去向 | 说明 |
|---|---|---|---|
| `UvcPreviewBridge.java` | Java | `classes3.dex` | 生命周期、USB、预览、帧分发、分析注入、状态注入、看门狗 |
| `UvcRecorder.java` | Java | `classes3.dex` | H.264 + AAC 编码与 MP4 封装 |
| `UvcStreamer.java` | Java | `classes3.dex` | RTMP 推流（自研编码 + pedro `RtmpClient`） |
| `UvcCamera2.smali` | smali | `classes2.dex` | 冒充 pedro 相机对象，接管 13 个方法 |
| `UvcCapability.smali` | smali | `classes2.dex` | 冒充 Camera2 能力对象，供 `RecordingParams` 查询 |

## 依赖（不在本目录）

三个 Java 类还依赖以下**已存在于工程内**的包，编译时需一并纳入 classpath：

| 包 | 来源 | 用途 |
|---|---|---|
| `com.jiangdg.*` | AndroidUSBCamera（libuvc 模块） | `USBMonitor`、`UVCCamera`、`IFrameCallback` |
| `androidx.core.*` | 原 APK 自带 | 少量工具类 |

> 若从零搭建：把 AndroidUSBCamera 的 `libuvc/src/main/java/com/jiangdg` 拷入源码树即可，
> 其原生库在 `libuvc/src/main/jniLibs/arm64-v8a/`。

## 编译

```bash
java -jar ecj.jar -encoding UTF-8 -source 1.8 -target 1.8 -proc:none -nowarn \
     -classpath android.jar -d classes @sources.txt

java -cp d8.jar com.android.tools.r8.D8 --min-api 31 --lib android.jar \
     --output dex @classes.txt
```

> `-encoding UTF-8` 不可省略，否则 Toast 中文会变成乱码常量。

## 放置位置

```
UvcCamera2.smali   → dec/smali_classes2/com/sonymobile/extmonitorapp/uvc/
UvcCapability.smali → dec/smali_classes2/com/sonymobile/extmonitorapp/uvc/
dex/classes.dex     → 合并时重命名为 classes3.dex
```

## 修改建议

| 需求 | 改动点 |
|---|---|
| 音频码率/采样率 | `UvcRecorder.setAudioParams` |
| 录像码率 | `UvcRecorder` 中 `KEY_BIT_RATE` |
| 分辨率优先级 | `UvcPreviewBridge.pickSize()` |
| 帧率（60fps） | 见 [docs/06](../docs/06-roadmap-and-limits.md)，共 5 处 |
| 诊断详细程度 | `UvcPreviewBridge.diag()` 调用点 |
