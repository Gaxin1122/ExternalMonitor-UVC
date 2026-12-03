<div align="center">

# ExternalMonitor-UVC

**让索尼 External Monitor 在任意 Android 手机上驱动标准 UVC 采集卡**

无需 Camera2 外接相机支持 · 保留原版全部界面与辅助功能 · 不改系统、单应用内生效

<p>
  <img src="https://img.shields.io/badge/适用平台-Android%2011%2B%20(arm64)-black?style=flat-square" height="20" alt="平台">
  <img src="https://img.shields.io/badge/原版版本-8.0.A.0.6-blue?style=flat-square" height="20" alt="版本">
  <img src="https://img.shields.io/badge/补丁集-v32-green?style=flat-square" height="20" alt="补丁集">
  <img src="https://img.shields.io/badge/%E5%8F%91%E5%B8%83%E5%86%85%E5%AE%B9-%E6%96%B9%E6%B3%95%20%2B%20%E4%BB%A3%E7%A0%81-orange?style=flat-square" height="20" alt="发布内容">
</p>

[**简体中文**](README.md) · [English](README.en.md)

[架构](#-技术实现路径) · [修改方法](#-修改方法总览) · [AI Agent 入口](#-如果你是-ai-agent请看这里) · [功能进度](#-功能进度) · [测试方法](#-测试方法) · [踩坑史](#-坑位清单按出现顺序) · [开发者说明](#️-开发者说明)

</div>

---

## ✨ 项目概述

索尼 **External Monitor**（`com.sonymobile.extmonitorapp`）是 Xperia 专属应用：它通过 **Camera2** 打开手机 HAL 暴露的"外接相机"，再叠加波形图、伪色、斑马纹等专业监看功能。

第三方 USB 采集卡（UVC 标准设备）在绝大多数手机上**不会**被 Camera2 暴露，因此原版应用装到别的手机上只能看到"未连接任何视频设备"。

本项目不改 Camera2（技术上不可能：`CameraManager` 是 final 类，设备来自 HAL），而是**在应用内部替换后端**：

```
索尼界面 ──► UvcCamera2（冒充 Camera2 设备对象）──► libuvc 直接驱动采集卡
                 │
                 ├─► UvcRecorder：H.264 + AAC → MP4
                 ├─► UvcStreamer：H.264 + AAC → RTMP
                 └─► ImageWriter：NV21 注入索尼分析管线 → 波形/伪色/斑马线
```

原版 UI、设置项、录制状态机、错误提示全部保留，只是"相机"换了一个实现。

- **🎥 任意 UVC 采集卡可用**：MS2109、MS2130 等标准 UVC 设备，1080p/720p/480p 自动协商
- **🎬 完整录制链路**：H.264 视频 + AAC 48 kHz 立体声 256 kbps，音画同步写入 MP4
- **📊 专业监看全部保留**：波形图、伪色、斑马纹、网格线、画面框线、中心标记
- **📡 RTMP 推流**：复用 pedro `RtmpClient`，直播平台可直接接收
- **🔄 热插拔自愈**：插拔、切模式、后台往返自动恢复，黑屏有看门狗兜底
- **🔍 全链路诊断**：`uvc_diag.txt` 记录每一步状态，无需 logcat 即可定位问题

---

## 📸 成果展示

<p align="center">
  <img src="screenshots/monitor-and-phone.jpg" width="820" alt="HDMI 信号源同时显示在显示器与手机"><br>
  <sub>HDMI 信号源经采集卡同时输出到显示器与手机，手机端叠加索尼原生监看工具</sub>
</p>

<p align="center">
  <img src="screenshots/monitoring-tools.jpg" width="820" alt="网格线、波形、伪色、斑马线"><br>
  <sub>网格线 / 框线 / 波形 / 伪色 / 斑马线 实时生效，左侧为分辨率、帧率与 USB 音频状态</sub>
</p>

**测试环境**：realme Neo8（RMX8899，ColorOS 17.0.1，第五代骁龙 8，12 GB）+ MacroSilicon MS2109 采集卡（USB 2.0 / UVC + UAC）

> [!IMPORTANT]
> **本仓库只提供「修改方法 + 修改代码」，不提供、也不分发任何 APK、dex、原生库或原版应用。**
> 你需要自行获取原版 `External Monitor 8.0.A.0.6`，按 [docs/02-build.md](docs/02-build.md) 在自己的机器上构建。
> 补丁以机器可应用的形式给出（[patches/manifest.json](patches/manifest.json) + `apply.py`），任何 AI Agent 都可一键复现。

---

## 🤖 如果你是 AI Agent，请看这里

> [!IMPORTANT]
> **执行入口**：[AGENTS.md](AGENTS.md) — 包含完整检查清单、命令顺序、安全红线。
> **实施步骤**：[docs/02-build.md](docs/02-build.md)（构建）→ [docs/03-patches.md](docs/03-patches.md)（补丁）→ [docs/04-testing.md](docs/04-testing.md)（验证）。
> **源码**：[src/](src/) 下的 3 个自研 Java 类 + 2 个新增 smali 类可直接使用，无需重写。

**关键约束（违反必然失败）**：

1. **不要重新编译资源**（`resources.arsc`、`res/`）——直接沿用原 APK 条目，否则索尼自带文案会乱码；
2. Java 源码必须用 **`-encoding UTF-8`** 编译，否则中文 Toast 变乱码；
3. 原生库必须 **STORED + `zipalign -p 4`**，否则高版本 Android 加载失败；
4. 签名用 **自有 key**，安装前必须**卸载原版**（签名不同无法覆盖）。

---

## 🧭 技术实现路径

### 总体思路

| 方案 | 可行性 | 结论 |
|---|---|---|
| 让 Camera2 认识 UVC 设备 | ❌ | `CameraManager` 是 final，设备列表来自 HAL，无法注入 |
| 改 HAL / 系统层 | ❌ | 需要 root 与定制 ROM |
| **在应用内替换相机后端** | ✅ | 采用：保留索尼全部 UI，只替换 `mCamera` 的实现 |

### 关键接口（索尼侧核心触点）

| 触点 | 位置 | 作用 |
|---|---|---|
| `openCamera()` | `MonitorProFragmentBase` | 相机为空时的兜底分支，注入预览启动 |
| `createCamera()` | `MonitorProFragment` / `RtmpFragment` | 返回我们的 `UvcCamera2` 而不是 `RtmpCamera2` |
| `stopRecord()` | `MonitorProFragment` | 转发给 `UvcRecorder.stop()` |
| `dispatchTouchEvent()` | `MonitorProActivity` | 包一层 try/catch，避免第三方库异常炸掉主线程 |
| `getPreviewSize()` | `ZoomController` | 空指针保护（预览未就绪时点击画面会崩） |
| `isExternalCamera()` | `ConnectionController` | 让索尼接受不存在的 UVC 相机 ID |
| 分辨率查询 | `Capability` | 空数组回退 1920×1080，避免查能力时崩溃 |

### 数据流

```
USBMonitor 检测设备 → 申请权限 → openDevice → UVCCamera.setPreviewSize(1080p,MJPEG)
      → setPreviewDisplay(Sony SurfaceView) → startPreview()
      → setFrameCallback(dispatcher, NV21)
              │
              ├─► UvcRecorder.onFrame()  → MediaCodec H.264 ─┐
              │                                              ├─► MediaMuxer → MP4
              ├─► 索尼 PCM 缓冲 → MediaCodec AAC ────────────┘
              │
              ├─► UvcStreamer.onFrame() → MediaCodec H.264 ─┐
              │                                            ├─► RtmpClient → 直播平台
              └─► feedAnalysis() → ImageWriter → 索尼分析管线（波形/伪色/斑马线）
```

详细时序与反射注入点见 [docs/01-architecture.md](docs/01-architecture.md)。

---

## 🔧 修改方法总览

### 代码构成

| 部分 | 内容 | 位置 |
|---|---|---|
| 新增 Java 类 | `UvcPreviewBridge`(1134行) / `UvcRecorder`(853) / `UvcStreamer`(450) | `classes3.dex` |
| 新增 smali 类 | `UvcCamera2` / `UvcCapability` | `classes2.dex` |
| Sony 侧补丁 | 8 个文件 | 见 [docs/03-patches.md](docs/03-patches.md) |
| pedro 侧补丁 | 4 个文件（PCM 探针、编码器入口） | 同上 |
| 原生库 | `libUVCCamera/libuvc/libusb100/libjpeg-turbo1500`（arm64） | `lib/arm64-v8a/` |
| 资源 | **原样沿用原版** | 不重建 |
| 机器可应用补丁 | 14 文件 / 21 处替换 / 2 个新增类 | [`patches/`](patches/) |

### 补丁清单（摘要）

| # | 文件 | 改动 | 目的 |
|---|---|---|---|
| 1 | `MonitorProFragmentBase.smali` | `openCamera()` 空分支调 `UvcPreviewBridge.tryStart` | 注入预览入口 |
| 2 | `MonitorProFragment.smali` | `createCamera` 返回 `UvcCamera2` | 接管相机 |
| 3 | `MonitorProFragment.smali` | `stopRecording()` 调 `UvcRecorder.stop()` | 停止录制 |
| 4 | `MonitorProFragment$4.smali` | 去掉 `getCameraId()!=null` 门控 | 停止后能重开画面 |
| 5 | `RtmpFragment.smali` | `createCamera` 返回 `UvcCamera2` | 推流页也走适配层 |
| 6 | `MonitorProActivity.smali` | `dispatchTouchEvent` 包 try/catch | 防触摸异常崩溃 |
| 7 | `EncodingView.smali` | 构造函数初始化 `mDrawBounds` | 防空指针 |
| 8 | `ZoomController.smali` | `getPreviewSize` 空保护（3 处） | 防点击画面崩溃 |
| 9 | `capability/Capability.smali` | 空分辨率数组回退 1920×1080 | 防假相机能力查询崩溃 |
| 10 | `connection/ConnectionController.smali` | `isExternalCamera` 加设备兜底（4 处） | 让索尼接受 UVC 相机 |
| 11 | `AudioPlayer$AudioThread.smali` | `read()` 后插 PCM 探针 | 音频源 A |
| 12 | `Camera2Base.smali` | `inputPCMData` 插探针 | 音频源 B |
| 13 | `MicrophoneManagerNoRecord.smali` | `write()` 插静音状态探针 | 诊断索尼静音 |
| 14 | `MicrophoneManager(.Manual).smali` | PCM 探针（各 1 处） | 覆盖 SYNC 模式 |
| 15 | 新增 `UvcCamera2.smali` | 冒充 pedro 相机 | 接管 13 个方法 |
| 16 | 新增 `UvcCapability.smali` | 冒充 Camera2 能力 | 供 `RecordingParams` 查询 |

补丁全部以 `patches/manifest.json` 的行级替换表示，执行 `python patches/apply.py dec` 即可一键应用并校验 sha256。

每个补丁的设计意图见 [docs/03-patches.md](docs/03-patches.md)；可执行的替换数据在 [patches/manifest.json](patches/manifest.json)。

---

## 📋 功能进度

| 功能 | 状态 | 说明 |
| :--- | :---: | :--- |
| UVC 预览（1080p/720p/480p） | ✅ 已可用 | 自动协商，MJPEG 解码 |
| 热插拔 | ✅ 已可用 | 先开 App 后插设备亦可 |
| 后台/设置页往返恢复 | ✅ 已可用 | 桥接层重新绑定 |
| 录像（H.264） | ✅ 已可用 | 1080p30，颜色/分辨率正确 |
| 录像音轨（AAC） | ✅ 已可用 | 48 kHz 立体声 256 kbps，与监听一致 |
| 停止录制 + 自动恢复画面 | ✅ 已可用 | 依赖 `onMinDurationReached` 回调 |
| 网格线 / 框线 / 中心标记 | ✅ 已可用 | 反射注入 `mSurfaceInfo.previewSize` |
| 伪色 / 波形 / 斑马纹 | ✅ 已可用 | ImageWriter 注入分析管线 |
| RTMP 推流 | ✅ 已可用 | 网页直播间实测通过 |
| 无设备提示画面 | ✅ 已可用 | 反射调用索尼 `showNoCameraView()` |
| 黑屏自愈 | ✅ 已可用 | 帧超时看门狗 + Surface 保活 |
| 60fps | 🚧 未实现 | 受采集卡（USB2）限制，见 [docs/06](docs/06-roadmap-and-limits.md) |
| 数码变焦 / 对焦 / 曝光 | 🚧 未实现 | 依赖 Camera2 控制项，UVC 需走标准控制协议 |
| 多 ABI（armeabi-v7a） | 🚧 未实现 | 需自行编译 32 位 libuvc |

---

## 🧪 测试方法

完整测试矩阵见 [docs/04-testing.md](docs/04-testing.md)，最小验证流程：

1. 装 APK → 插采集卡 → 授权 → 出画面
2. 录 10 秒 → 播放，确认画面颜色 + 音轨
3. 打开波形/伪色/斑马纹
4. 录制中拔插设备 → 提示画面 → 插回自动恢复
5. 切「显示器模式 / 流式传输模式」往返
6. RTMP 推流 → 网页直播间确认画面与声音

诊断文件：`Android/data/com.sonymobile.extmonitorapp/files/uvc_diag.txt`

关键行判读表见 [docs/04-testing.md#诊断判读](docs/04-testing.md)。

---

## 🩹 坑位清单（按出现顺序）

这份清单是本项目最值钱的部分——**每一个坑都真实发生过并已修复**，完整原因与修法见 [docs/05-troubleshooting.md](docs/05-troubleshooting.md)。

| # | 症状 | 根因一句话 |
|---|---|---|
| 1 | 装上闪退 | 假相机 ID 让 `getCameraCharacteristics` 抛异常 |
| 2 | 点击画面崩溃 | `ZoomController.setPreviewSize` 是父类私有方法 |
| 3 | 录像颜色错乱 | YUYV 被当 NV21 读，必须用 `PIXEL_FORMAT_NV21` |
| 4 | 画面斜叠 | 1080 被 16 对齐成 1072 |
| 5 | 红蓝互换 | NV21 的 U/V 顺序被多余交换 |
| 6 | 停止按钮没反应 | 状态机等 `onMinDurationReached` |
| 7 | 停止后黑屏 | `doOpenCamera` 被 `cameraId != null` 挡掉 |
| 8 | 网格线不显示 | `mSurfaceInfo.previewSize` 为 null 导致 `onCameraOpened` 抛异常 |
| 9 | 波形报 `BufferOverflow` | 未按真实 `rowStride`/`pixelStride` 填充 |
| 10 | 音频无声（有音轨） | `mIsCameraConnected=false` → 索尼把 PCM 置零 |
| 11 | 音质突然变差 | 第二个 `AudioRecord` 抢占 UAC 路由 |
| 12 | 音轨整个缺失 | 2.5 秒无 PCM 就把音轨判死 |
| 13 | PCM 被判成静音 | 取址用 `position`，而索尼的 position 停在 0 |
| 14 | 推流报错 | 流式页 `RtmpFragment` 自己 new 了原生相机 |
| 15 | 推流有码率无画面 | pedro 编码器从未 prepare（被适配层短路） |
| 16 | 中文提示乱码 | ecj 按 GBK 编译 UTF-8 源码 |
| 17 | 必须切后台才恢复 | 遮罩把 SurfaceView 设 INVISIBLE → Surface 被销毁 → 死锁 |

---

## 🛡️ 安全保障与免责

- **本仓库不包含任何安装包**：没有 APK、没有 dex、没有原生库二进制，也没有原版应用；
- 按本仓库流程自行构建出的产物为**自签名**，与原版签名不同，**安装前必须卸载原版**（会丢失原版应用数据）；
- 修改仅作用于应用进程内，**不改系统、不 root、不影响其他应用**；
- 采集卡与手机构成功率风险自负；建议先用 `docs/04-testing.md` 的最小流程验证再正式使用；
- 分发涉及第三方开源库，需遵守各自协议（见致谢）。

---

## 🛠️ 开发者说明

<details>
<summary><b>点此展开：环境准备、构建命令、目录结构（面向开发者与 AI Agent）</b></summary>

### 1. 环境准备

| 工具 | 版本 | 用途 |
|---|---|---|
| JDK | 17（Temurin） | 运行 apktool / d8 / apksigner / ecj |
| apktool | 2.11.1 | 反编译与回编译 smali |
| android.jar | platform-35 | 编译 Java 源码 |
| ecj | 3.33 | 编译自研 Java 类 |
| d8 | build-tools 35 | 生成 `classes3.dex` |
| zipalign / apksigner | build-tools 35 | 对齐与签名 |
| AndroidUSBCamera | 开源（libuvc 模块） | arm64 `.so` 与 `com.jiangdg.*` Java 封装 |

### 2. 构建流程（摘要）

```bash
# 1) 反编译原版
apktool d -f -p framework -o dec orig.apk

# 2) 应用补丁（自动校验）
python patches/apply.py dec
# 3) 回编译
java -Djava.io.tmpdir=tmp apktool.jar b -p framework -o unsigned.apk dec

# 4) 编译自研 Java（必须带 -encoding UTF-8）
java -jar ecj.jar -encoding UTF-8 -source 1.8 -target 1.8 \
     -classpath android.jar -d classes @sources.txt

# 5) 生成 classes3.dex
d8 --min-api 31 --lib android.jar --output dex classes/**/*.class

# 6) 合并：原 APK 全部条目 + 重建后的 dex1/dex2 + classes3.dex + .so(STORED)
python assemble.py

# 7) 对齐与签名
zipalign -p -f 4 merged.apk aligned.apk
apksigner sign --min-sdk-version 31 --v1 false --v2 true --v3 true \
          --key key.pk8 --cert cert.der --out final.apk aligned.apk
```

完整命令、`assemble.py` 全文与常见报错见 [docs/02-build.md](docs/02-build.md)。

### 3. 目录结构

```text
ExternalMonitor-UVC/
├── README.md                    # 中文说明（本文档）
├── README.en.md                 # English README
├── NOTICE.md                    # 版权与「不分发 APK」声明
├── screenshots/                 # 成果展示截图
├── AGENTS.md                    # AI Agent 执行规范（含红线与检查清单）
├── docs/
│   ├── 01-architecture.md       # 架构、时序、反射注入点
│   ├── 02-build.md              # 工具链、构建脚本、产物校验
│   ├── 03-patches.md            # 16 个补丁的设计意图与关键片段
│   ├── 04-testing.md            # 测试矩阵、诊断判读
│   ├── 05-troubleshooting.md    # 17 个坑的完整分析
│   └── 06-roadmap-and-limits.md # 60fps 可行性、多 ABI、已知限制
├── patches/
│   ├── manifest.json          # 机器可应用补丁（行级替换 + sha256）
│   ├── apply.py               # 一键应用与校验
│   └── new/*.smali            # 两个新增类的完整源码
└── src/
    ├── UvcPreviewBridge.java    # 生命周期/预览/帧分发/诊断
    ├── UvcRecorder.java         # 录像编码与封装
    ├── UvcStreamer.java         # RTMP 推流
    └── UvcCamera2.smali / UvcCapability.smali
```

</details>

---

## 🙏 致谢

| 项目 | 协议 | 用途 |
|---|---|---|
| [jiangdongguo/AndroidUSBCamera](https://github.com/jiangdongguo/AndroidUSBCamera) | Apache-2.0 | UVC 驱动（libuvc + libusb + libjpeg-turbo）与 Java 封装 |
| [pedroSG94/RootEncoder](https://github.com/pedroSG94/RootEncoder) | Apache-2.0 | 索尼应用内置的录制/推流框架（被本项目接管） |
| [libuvc](https://github.com/libuvc/libuvc) | Apache-2.0 | USB Video Class 用户态驱动 |
| [libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo) | BSD-3 | MJPEG 解码 |

> 原始 APK 版权归 Sony Mobile Communications 所有。本项目仅为**互操作性研究与非商业个人使用**，
> 不包含、也不再分发原版应用本体；使用者需自行从官方渠道获取原版安装包。
> 原版下载页：<https://www.apkmirror.com/apk/sony-mobile-communications/external-monitor/external-monitor-8-0-a-0-6-release/external-monitor-8-0-a-0-6-android-apk-download/>
