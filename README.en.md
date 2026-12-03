<div align="center">

# ExternalMonitor-UVC

**Make Sony External Monitor drive any standard UVC capture card on any Android phone**

No Camera2 external-camera support required · Full original UI and assist tools preserved · System untouched, all changes stay inside the app

<p>
  <img src="https://img.shields.io/badge/Platform-Android%2011%2B%20(arm64)-black?style=flat-square" height="20" alt="Platform">
  <img src="https://img.shields.io/badge/Stock%20version-8.0.A.0.6-blue?style=flat-square" height="20" alt="Stock version">
  <img src="https://img.shields.io/badge/Patch%20set-v32-green?style=flat-square" height="20" alt="Patch set">
  <img src="https://img.shields.io/badge/Contents-method%20%2B%20code-orange?style=flat-square" height="20" alt="Contents">
</p>

[**简体中文**](README.md) · **English**

[Architecture](#-how-it-works) · [Modifications](#-what-gets-modified) · [AI Agent entry](#-if-you-are-an-ai-agent) · [Feature status](#-feature-status) · [Testing](#-testing) · [Pitfall log](#-pitfall-log) · [Developer notes](#️-developer-notes)

</div>

---

## ✨ Overview

Sony **External Monitor** (`com.sonymobile.extmonitorapp`) is an Xperia-only app. It opens the "external camera" exposed by the phone's Camera2 HAL and overlays professional monitoring tools such as waveform, false color and zebra.

Third-party USB capture cards (standard UVC devices) are **not** exposed through Camera2 on the vast majority of phones, so the stock app on a non-Sony device only ever shows "no video device connected".

This project does not modify Camera2 — that is technically impossible (`CameraManager` is `final` and the device list comes from the HAL). Instead it **replaces the camera backend inside the app**:

```
Sony UI ──► UvcCamera2 (pretends to be a Camera2 device) ──► libuvc drives the capture card
                 │
                 ├─► UvcRecorder: H.264 + AAC → MP4
                 ├─► UvcStreamer: H.264 + AAC → RTMP
                 └─► ImageWriter: NV21 injected into Sony's analysis pipeline → waveform / false color / zebra
```

The stock UI, settings, recording state machine and error dialogs are all preserved — only the camera implementation is swapped.

- **🎥 Any UVC capture card works** — MS2109, MS2130 and other standard UVC devices; 1080p/720p/480p negotiated automatically
- **🎬 Complete recording pipeline** — H.264 video plus AAC 48 kHz stereo 256 kbps, muxed into MP4
- **📊 All assist tools preserved** — waveform, false color, zebra, grid, frame lines, center marker
- **📡 RTMP streaming** — reuses pedro's `RtmpClient`; live platforms receive it directly
- **🔄 Self-healing hot-plug** — plug/unplug, mode switching and background round trips recover automatically
- **🔍 End-to-end diagnostics** — `uvc_diag.txt` records every step; no logcat needed

---

## 📸 Screenshots

<p align="center">
  <img src="screenshots/monitor-and-phone.jpg" width="820" alt="HDMI source shown on both the monitor and the phone"><br>
  <sub>An HDMI source fed through the capture card to a monitor and the phone simultaneously, with Sony's native monitoring tools overlaid</sub>
</p>

<p align="center">
  <img src="screenshots/monitoring-tools.jpg" width="820" alt="Grid, waveform, false color and zebra"><br>
  <sub>Grid / frame lines / waveform / false color / zebra all active; resolution, frame rate and USB audio status on the left</sub>
</p>

**Test setup**: realme Neo8 (RMX8899, ColorOS 17.0.1, Snapdragon 8 Gen 5, 12 GB) + MacroSilicon MS2109 capture card (USB 2.0 / UVC + UAC)

> [!IMPORTANT]
> **This repository ships the method and the code only. It does not contain or distribute any APK, dex, native library or the original app.**
> Obtain stock `External Monitor 8.0.A.0.6` yourself and build it locally following [docs/02-build.md](docs/02-build.md).
> The patches are machine-applicable ([patches/manifest.json](patches/manifest.json) + `apply.py`), so any AI agent can reproduce them in one command.

---

## 🤖 If you are an AI agent

> [!IMPORTANT]
> **Entry point**: [AGENTS.md](AGENTS.md) — checklist, command order and hard constraints.
> **Steps**: [docs/02-build.md](docs/02-build.md) (build) → [docs/03-patches.md](docs/03-patches.md) (patches) → [docs/04-testing.md](docs/04-testing.md) (verify).
> **Source**: [src/](src/) contains 3 self-written Java classes plus 2 new smali classes, ready to compile.
>
> **Language note**: the detailed docs under docs/ are currently written in Chinese. The machine-applicable patch ([patches/manifest.json](patches/manifest.json)) and the source code are language-neutral, so an agent can execute them without reading Chinese.

**Hard constraints (violating any of them guarantees failure)**:

1. **Never rebuild resources** (`resources.arsc`, `res/`) — copy the original entries verbatim, otherwise Sony's built-in strings turn into mojibake;
2. Compile Java sources with **`-encoding UTF-8`**, otherwise Chinese toasts become mojibake constants;
3. Native libraries must be **STORED + `zipalign -p 4`**, otherwise recent Android versions refuse to load them;
4. Sign with your own key — the stock app **must be uninstalled first** (different signature).

---

## 🧭 How it works

### Overall approach

| Option | Feasible | Conclusion |
|---|---|---|
| Make Camera2 recognize UVC devices | ❌ | `CameraManager` is final; the device list comes from the HAL |
| Patch the HAL / system | ❌ | Requires root and a custom ROM |
| **Replace the camera backend inside the app** | ✅ | Adopted: keep the whole Sony UI, swap only `mCamera` |

### Key hooks (the Sony side only needs a few)

| Hook | Location | Purpose |
|---|---|---|
| `openCamera()` | `MonitorProFragmentBase` | Fallback branch when no camera exists; injects our preview start |
| `createCamera()` | `MonitorProFragment` / `RtmpFragment` | Returns our `UvcCamera2` instead of `RtmpCamera2` |
| `stopRecord()` | `MonitorProFragment` | Forwards to `UvcRecorder.stop()` |
| `dispatchTouchEvent()` | `MonitorProActivity` | Wrapped in try/catch so third-party exceptions cannot kill the main thread |
| `getPreviewSize()` | `ZoomController` | Null guard (tapping the preview before it is ready used to crash) |
| `isExternalCamera()` | `ConnectionController` | Lets Sony accept a non-existent UVC camera id |
| Size queries | `Capability` | Empty array falls back to 1920×1080 |

### Data flow

```
USBMonitor detects device → request permission → openDevice → UVCCamera.setPreviewSize(1080p, MJPEG)
      → setPreviewDisplay(Sony SurfaceView) → startPreview()
      → setFrameCallback(dispatcher, NV21)
              │
              ├─► UvcRecorder.onFrame()  → MediaCodec H.264 ─┐
              │                                              ├─► MediaMuxer → MP4
              ├─► Sony PCM buffer → MediaCodec AAC ──────────┘
              │
              ├─► UvcStreamer.onFrame() → MediaCodec H.264 ─┐
              │                                            ├─► RtmpClient → live platform
              └─► feedAnalysis() → ImageWriter → Sony analysis pipeline
```

Detailed sequencing and reflection injection points: [docs/01-architecture.md](docs/01-architecture.md).

---

## 🔧 What gets modified

### Code layout

| Part | Contents | Location |
|---|---|---|
| New Java classes | `UvcPreviewBridge` (1134 lines) / `UvcRecorder` (853) / `UvcStreamer` (450) | `classes3.dex` |
| New smali classes | `UvcCamera2` / `UvcCapability` | `classes2.dex` |
| Sony-side patches | 8 files | [docs/03-patches.md](docs/03-patches.md) |
| pedro-side patches | 4 files (PCM taps, encoder entry) | same |
| Native libraries | `libUVCCamera / libuvc / libusb100 / libjpeg-turbo1500` (arm64) | `lib/arm64-v8a/` |
| Resources | **Reused verbatim from stock** | never rebuilt |
| Machine-applicable patch | 14 files / 21 replacements / 2 new classes | [`patches/`](patches/) |

### Patch summary

| # | File | Change | Purpose |
|---|---|---|---|
| 1 | `MonitorProFragmentBase.smali` | `openCamera()` empty branch calls `UvcPreviewBridge.tryStart` | Inject preview entry |
| 2 | `MonitorProFragment.smali` | `createCamera` returns `UvcCamera2` | Take over the camera |
| 3 | `MonitorProFragment.smali` | `stopRecording()` calls `UvcRecorder.stop()` | Stop recording |
| 4 | `MonitorProFragment$4.smali` | Removes the `getCameraId()!=null` gate | Allows reopening after stop |
| 5 | `RtmpFragment.smali` | `createCamera` returns `UvcCamera2` | Streaming page uses the adapter too |
| 6 | `MonitorProActivity.smali` | `dispatchTouchEvent` wrapped in try/catch | Prevents touch-related crashes |
| 7 | `EncodingView.smali` | Constructor initializes `mDrawBounds` | Null-pointer guard |
| 8 | `ZoomController.smali` | `getPreviewSize` null guard (3 spots) | Prevents tap-to-crash |
| 9 | `capability/Capability.smali` | Empty size array falls back to 1920×1080 | Prevents capability-query crash |
| 10 | `connection/ConnectionController.smali` | `isExternalCamera` device fallback (4 spots) | Makes Sony accept the UVC camera |
| 11 | `AudioPlayer$AudioThread.smali` | PCM tap after `read()` | Audio source A |
| 12 | `Camera2Base.smali` | Tap inside `inputPCMData` | Audio source B |
| 13 | `MicrophoneManagerNoRecord.smali` | Mute-state probe in `write()` | Diagnoses Sony-side muting |
| 14 | `MicrophoneManager(.Manual).smali` | PCM taps (one each) | Covers SYNC mode |
| 15 | new `UvcCamera2.smali` | Impersonates pedro's camera | Overrides 13 methods |
| 16 | new `UvcCapability.smali` | Impersonates Camera2 capability | Feeds `RecordingParams` |

All patches are encoded as line-addressed replacements in `patches/manifest.json`; run `python patches/apply.py dec` to apply and verify them in one go.

Design intent for each patch: [docs/03-patches.md](docs/03-patches.md); executable data: [patches/manifest.json](patches/manifest.json).

---

## 📋 Feature status

| Feature | Status | Notes |
| :--- | :---: | :--- |
| UVC preview (1080p/720p/480p) | ✅ Working | Auto negotiation, MJPEG decode |
| Hot-plug | ✅ Working | Even when the app starts before the device |
| Background / settings round trip | ✅ Working | Bridge rebinds on change |
| Recording (H.264) | ✅ Working | 1080p30, correct color and resolution |
| Recording audio (AAC) | ✅ Working | 48 kHz stereo 256 kbps, matches monitoring |
| Stop recording + auto resume | ✅ Working | Relies on the `onMinDurationReached` callback |
| Grid / frame lines / center marker | ✅ Working | `mSurfaceInfo.previewSize` injected via reflection |
| False color / waveform / zebra | ✅ Working | Frames injected via ImageWriter |
| RTMP streaming | ✅ Working | Verified in a web live room |
| No-device screen | ✅ Working | Calls Sony's `showNoCameraView()` |
| Black-screen self-healing | ✅ Working | Frame-timeout watchdog + surface keep-alive |
| 60 fps | 🚧 Not implemented | Limited by the capture card (USB 2.0), see [docs/06](docs/06-roadmap-and-limits.md) |
| Digital zoom / focus / exposure | 🚧 Not implemented | Needs UVC control transfers rather than Camera2 controls |
| Multi-ABI (armeabi-v7a) | 🚧 Not implemented | Requires building 32-bit libuvc |

---

## 🧪 Testing

Full matrix in [docs/04-testing.md](docs/04-testing.md). Minimal flow:

1. Install the APK you built → plug in the capture card → grant permission → picture appears
2. Record 10 seconds → play back; check color and audio
3. Enable waveform / false color / zebra
4. Unplug while recording → notice screen → replug → recovers automatically
5. Switch between "Display mode" and "Streaming mode" and back
6. RTMP push → confirm picture and sound in the web live room

Diagnostics file: `Android/data/com.sonymobile.extmonitorapp/files/uvc_diag.txt`

Log interpretation table: [docs/04-testing.md](docs/04-testing.md).

---

## 🩹 Pitfall log

This is the most valuable part of the project — **every item below actually happened and has been fixed**. Full root-cause analysis in [docs/05-troubleshooting.md](docs/05-troubleshooting.md).

| # | Symptom | Root cause in one line |
|---|---|---|
| 1 | Crashes on launch | A fake camera id makes `getCameraCharacteristics` throw |
| 2 | Crash when tapping the preview | `ZoomController.setPreviewSize` is private in the superclass |
| 3 | Recording shows wrong colors | Raw YUYV was read as NV21; must use `PIXEL_FORMAT_NV21` |
| 4 | Skewed picture | 1080 was aligned to 1072 |
| 5 | Red/blue swapped | U/V order was flipped unnecessarily |
| 6 | Stop button does nothing | The state machine waits for `onMinDurationReached` |
| 7 | Black screen after stopping | `doOpenCamera` was gated on `cameraId != null` |
| 8 | Grid lines missing | `mSurfaceInfo.previewSize` was null, so `onCameraOpened` threw |
| 9 | Waveform throws `BufferOverflow` | Plane fill ignored real `rowStride` / `pixelStride` |
| 10 | Audio track present but silent | `mIsCameraConnected=false` made Sony zero the PCM |
| 11 | Audio quality drops while recording | A second `AudioRecord` hijacked the UAC route |
| 12 | Audio track missing entirely | "No PCM within 2.5 s ⇒ drop the audio track" timeout |
| 13 | PCM judged as silence | Address computed from `position`, which Sony leaves at 0 |
| 14 | Streaming fails immediately | `RtmpFragment` created its own stock camera |
| 15 | Streaming sends bitrate but no picture | pedro's encoder was never prepared (short-circuited by the adapter) |
| 16 | Some Chinese toasts are mojibake | `ecj` compiled UTF-8 sources as GBK |
| 17 | Only recovers after backgrounding for a few seconds | The overlay set the SurfaceView INVISIBLE → Surface destroyed → deadlock |

---

## 🛡️ Safety and disclaimer

- **This repository contains no installable package**: no APK, no dex, no native libraries, and no copy of the original app;
- Any APK you build from these instructions is **self-signed** and differs from the stock signature — **uninstall the stock app first** (its data will be lost);
- The modification only affects the app's own process; **no system changes, no root, no impact on other apps**;
- Compatibility with your capture card and phone is your own risk; validate with the minimal flow in `docs/04-testing.md` first;
- Distribution of third-party open-source components must follow their respective licenses (see Acknowledgements).

---

## 🛠️ Developer notes

<details>
<summary><b>Expand: environment, build commands, repository layout (for developers and AI agents)</b></summary>

### 1. Environment

| Tool | Version | Purpose |
|---|---|---|
| JDK | 17 (Temurin) | Runs apktool / d8 / apksigner / ecj |
| apktool | 2.11.1 | Decode and rebuild smali |
| android.jar | platform-35 | Compile classpath |
| ecj | 3.33 | Compiles the self-written Java classes |
| d8 | build-tools 35 | Produces `classes3.dex` |
| zipalign / apksigner | build-tools 35 | Alignment and signing |
| AndroidUSBCamera | open source (libuvc module) | arm64 `.so` and the `com.jiangdg.*` Java wrapper |

### 2. Build flow (summary)

```bash
# 1) Decode stock APK
apktool d -f -p framework -o dec orig.apk

# 2) Apply patches (auto-verified)
python patches/apply.py dec

# 3) Rebuild
java -Djava.io.tmpdir=tmp apktool.jar b -p framework -o unsigned.apk dec

# 4) Compile self-written Java (the -encoding flag is mandatory)
java -jar ecj.jar -encoding UTF-8 -source 1.8 -target 1.8 \
     -classpath android.jar -d classes @sources.txt

# 5) Produce classes3.dex
d8 --min-api 31 --lib android.jar --output dex classes/**/*.class

# 6) Merge: every stock entry + rebuilt dex1/dex2 + classes3.dex + .so (STORED)
python assemble.py

# 7) Align and sign
zipalign -p -f 4 merged.apk aligned.apk
apksigner sign --min-sdk-version 31 --v1 false --v2 true --v3 true \
          --key key.pk8 --cert cert.der --out final.apk aligned.apk
```

Full commands, the complete `assemble.py` and common errors: [docs/02-build.md](docs/02-build.md).

### 3. Repository layout

```text
ExternalMonitor-UVC/
├── README.md                    # Chinese README
├── README.en.md                 # English README (this file)
├── AGENTS.md                    # AI agent execution spec (constraints and checklist)
├── NOTICE.md                    # Copyright and "no binary distribution" notice
├── screenshots/                 # Screenshots
├── docs/
│   ├── 01-architecture.md       # Architecture, sequencing, reflection injection points
│   ├── 02-build.md              # Toolchain, build scripts, artifact verification
│   ├── 03-patches.md            # Design intent of the 16 patches
│   ├── 04-testing.md            # Test matrix, diagnostics interpretation
│   ├── 05-troubleshooting.md    # Full analysis of the 17 pitfalls
│   └── 06-roadmap-and-limits.md # 60 fps feasibility, multi-ABI, known limits
├── patches/
│   ├── manifest.json            # Machine-applicable patch (line replacements + sha256)
│   ├── apply.py                 # One-shot apply and verify
│   └── new/*.smali              # Full source of the two new classes
└── src/
    ├── UvcPreviewBridge.java    # Lifecycle / preview / frame dispatch / diagnostics
    ├── UvcRecorder.java         # Recording encoder and muxer
    ├── UvcStreamer.java         # RTMP streaming
    └── UvcCamera2.smali / UvcCapability.smali
```

</details>

---

## 🙏 Acknowledgements

| Project | License | Usage |
|---|---|---|
| [jiangdongguo/AndroidUSBCamera](https://github.com/jiangdongguo/AndroidUSBCamera) | Apache-2.0 | UVC driver (libuvc + libusb + libjpeg-turbo) and Java wrapper |
| [pedroSG94/RootEncoder](https://github.com/pedroSG94/RootEncoder) | Apache-2.0 | Recording/streaming framework bundled with the Sony app (taken over here) |
| [libuvc](https://github.com/libuvc/libuvc) | Apache-2.0 | USB Video Class user-space driver |
| [libjpeg-turbo](https://github.com/libjpeg-turbo/libjpeg-turbo) | BSD-3 | MJPEG decoding |

> The original APK is copyright Sony Mobile Communications. This project is provided for **interoperability research and non-commercial personal use** only;
> it does not contain and does not redistribute the original application. Obtain the stock package from an official channel yourself.
> Stock download page: <https://www.apkmirror.com/apk/sony-mobile-communications/external-monitor/external-monitor-8-0-a-0-6-release/external-monitor-8-0-a-0-6-android-apk-download/>
