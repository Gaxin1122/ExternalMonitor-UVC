# 04 · 测试方法

## 4.1 测试环境

| 项 | 要求 |
|---|---|
| 手机 | Android 11+ / arm64 |
| 采集卡 | 标准 UVC（如 MS2109 / MS2130），带 HDMI 输入 |
| 信号源 | 任意 HDMI 输出设备（电脑、相机、机顶盒） |
| 数据线 | 支持数据传输的 Type-C 线（**不是**充电线） |
| 可选 | 局域网 RTMP 服务端（推流测试） |

---

## 4.2 测试矩阵

| 编号 | 用例 | 前置 | 期望 |
|---|---|---|---|
| T1 | 首次启动（无设备） | 不插卡 | 显示"未连接任何视频设备"提示画面 |
| T2 | 插卡出画面 | T1 之后插卡并授权 | 2 秒内出画面 |
| T3 | 先插卡后启动 | 插卡→开 App | 直接出画面 |
| T4 | 录像 | T2 | 录 10 秒，回放画面颜色正常 |
| T5 | 录像音轨 | T4 | 回放**有声音**，与监听一致 |
| T6 | 停止录制 | T4 | 点停止能立即停止，画面自动恢复 |
| T7 | 网格/框线/中心标记 | T2 | 设置里开启后画面出现对应线 |
| T8 | 伪色 | T2 | 画面变为伪色映射 |
| T9 | 波形 | T2 | 底部/角落出现波形图 |
| T10 | 斑马纹 | T2 | 高亮区域出现斑马纹 |
| T11 | 录制中拔卡 | T4 | 显示"无输入信号"提示，不崩 |
| T12 | 重新插卡 | T11 之后 | 自动恢复画面 |
| T13 | 切模式往返 | T2 | 显示器模式 ↔ 流式处理模式，画面各正常 |
| T14 | 后台往返 | T2 | 回桌面 5 秒再回来，画面恢复 |
| T15 | RTMP 推流 | 有服务端 | 网页直播间能看到画面与声音 |

---

## 4.3 逐项操作步骤

### T1–T3 基础预览

1. 安装 APK（**先卸载原版**）
2. 不插采集卡，打开 App → 应看到提示画面
3. 插入采集卡 → 系统弹"允许访问 USB 设备" → 允许
4. 画面出现后观察：分辨率、颜色、是否卡顿

> 若插卡后无反应，检查：OTG 是否开启、线是否支持数据、采集卡指示灯。

### T4–T6 录像

1. 点红色录制按钮
2. 录制时观察：画面是否流畅、声音是否与监听一致
3. 10 秒后点停止
4. 打开相册播放：
   - 画面：颜色正常（不是红蓝互换、不是绿屏/花屏）
   - 声音：有声音且与录制时的监听音质一致
   - 时长：与录制时间相符

### T7–T10 辅助功能

在设置中依次开启网格线、伪色、波形、斑马纹，观察画面是否即时变化。

> 波形/伪色依赖分析帧注入，若全部无反应，见 [05-troubleshooting.md](05-troubleshooting.md) 第 9 条。

### T11–T12 热插拔

录制中直接拔掉采集卡 → 应显示提示画面且不崩溃 → 插回 → 自动恢复。

### T13–T14 模式切换与后台

- 底部"模式"按钮切换显示器/流式处理
- Home 键回桌面，等 5 秒，从最近任务回到 App

### T15 推流

1. 起 RTMP 服务端（例：`ffmpeg -listen 1 -i rtmp://0.0.0.0:1935/live/test -c copy out.flv`）
2. App 内填入 `rtmp://<PC-IP>:1935` + 推流码
3. 开始推流
4. 用网页后台或 `ffplay rtmp://<PC-IP>:1935/...` 验证

---

## 4.4 诊断文件

位置：

```
Android/data/com.sonymobile.extmonitorapp/files/uvc_diag.txt
Android/data/com.sonymobile.extmonitorapp/files/uvc_crash.txt
```

`uvc_diag.txt` 是追加写入的，包含全部关键状态。**测试异常时只需提供此文件 + 机型 + Android 版本 + 失败步骤。**

---

## 4.5 诊断判读

### 正常启动应有的完整序列

```
preview started 1920x1080
no-camera ui hide
mIsCameraConnected forced true
analysis feed ready 1920x1080
plane layout yRow=1920 uRow=1920 uPix=2 vPix=2
first analysis frame fed
first frame, hiding no-camera overlay
```

### 逐行含义

| 日志行 | 含义 | 缺失说明 |
|---|---|---|
| `ensurePreview opened=false device=true` | 检测到设备，开始打开 | `device=false` → USB 枚举失败 |
| `surfaceCreated opened=...` | Surface 建立 | 不出现 → 界面未就绪 |
| `preview started WxH` | 相机出流成功 | 不出现 → 打开失败 |
| `analysis feed ready WxH` | 分析通道建立 | 不出现 → `mImageReaderController` 反射失败 |
| `plane layout yRow=.. uRow=.. uPix=..` | YUV 平面布局 | `uPix=1` 与 `2` 填充方式不同 |
| `first analysis frame fed` | 首帧进入索尼管线 | 不出现 → 波形/伪色必然无反应 |
| `no-camera ui show / hide` | 遮罩状态切换 | 反复 show → 见 05 第 17 条 |
| `watchdog restart #N idle=...ms` | 帧超时重启 | 频繁出现 → 取流不稳定 |
| `surface forced visible` | 强制恢复 Surface 可见 | — |
| `overlay forced gone` | 强制摘掉遮罩 | — |
| `first PCM src=1 bytes=...` | 音频源已锁定 | 不出现 → 音频链路未启动 |
| `audio format {...}` | AAC 编码器成型 | 不出现 → 编码器未收到输入 |
| `muxer started video=.. audio=..` | 封装开始 | `audio=-1` → 音轨未建立 |
| `audio samples=N` | 音频样本持续写入 | 不增长 → 写入失败 |
| `rtmp connect rtmp://...` | 推流连接 | 不出现 → 流式页未走适配层 |
| `rtmp cb onConnectionSuccessRtmp` | 服务器接受推流 | 无 → 地址/密钥错误 |
| `rtmp cb onNewBitrateRtmp N` | 每秒上行码率 | 持续有 → 数据在发 |

### 典型故障对照

| 现象 | 关键日志 | 结论 |
|---|---|---|
| 完全无画面 | 无 `preview started` | 打开失败，看前一行 |
| 有画面无声音 | 无 `first PCM` | 音频未启动 |
| 有音轨但静音 | `NoRecord.write ... noSignal=true` | 索尼把 PCM 置零 |
| 录像无声 | 有 `audio format` 无 `audio samples` | 编码器无输出 |
| 波形无反应 | 无 `first analysis frame fed` | 分析注入失败 |
| 推流黑屏 | 有 `onConnectionSuccess` 有码率 | 流内容问题，非连接问题 |
| 必须切后台恢复 | 反复 `no-camera ui show` + 无帧 | Surface 被遮罩隐藏，见 05 第 17 条 |

---

## 4.6 证据收集清单

提交问题时请附：

1. `uvc_diag.txt`
2. 机型 + Android 版本（设置 → 关于手机）
3. 失败的具体用例编号（如 T5）
4. 若崩溃：`uvc_crash.txt` 或 `adb logcat -b crash`
