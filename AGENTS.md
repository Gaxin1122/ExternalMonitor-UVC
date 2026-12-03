# AGENTS.md — AI Agent 执行规范

本文件面向**自动执行**的 AI Agent。目标：从索尼原版 APK 出发，产出可在非索尼 Android 手机上驱动 UVC 采集卡的安装包。

> **本仓库不含任何二进制产物**（无 APK / dex / 原生库 / 原版应用）。安装包必须由你在本地按本文档流程构建。

> 人类读者请先看 [README.md](README.md)。

---

## 0. 前置检查（缺一不可，逐条确认后再动手）

| 检查 | 通过标准 | 不通过怎么办 |
|---|---|---|
| 原版 APK | `External Monitor 8.0.A.0.6`，约 31.8 MB | **需自行获取**，见 README 末尾链接 |
| 包名 | `com.sonymobile.extmonitorapp` | 版本不符时，补丁锚点需重新定位 |
| JDK | 17.x | 其它版本 apksigner 可能失败 |
| apktool | 2.11.1 | 低版本无法正确回编译资源表 |
| 磁盘 | ≥ 2 GB 空闲 | 反编译树约 600 MB |
| 目标机 | arm64 + Android 11+ | 32 位需另行编译 `armeabi-v7a` 的 `.so` |

---

## 1. 执行顺序（严格按序，不可并行）

```
[1] 反编译
      ↓
[2] 应用补丁（14 文件/21 替换 + 创建 2 个新类）  ← python patches/apply.py dec
      ↓
[3] 校验补丁结果                ← python patches/apply.py dec --verify
      ↓
[4] 回编译得到 unsigned.apk
      ↓
[5] 编译自研 Java 类 → classes3.dex   ← src/*.java + com.jiangdg 封装（必须 -encoding UTF-8）
      ↓
[6] 合并 APK（原条目 + dex1/dex2 + classes3.dex + .so STORED）
      ↓
[7] zipalign -p 4 → apksigner 签名
      ↓
[8] 产物自检（见 §5）
      ↓
[9] 真机测试（docs/04-testing.md）
```

**为什么必须按序**：第 [2] 步改的是第 [4] 步的输入（新类也由该步创建）；第 [5] 步的 dex 必须由同一份源码树编译；第 [6] 步依赖前三者的产物。

---

## 2. 红线（违反必然失败）

### 2.1 不要重建资源

合并 APK 时，**除下面这些文件外，全部条目必须原样拷贝原 APK**：

```
只替换：classes.dex、classes2.dex
只新增：classes3.dex、lib/arm64-v8a/*.so
其余（resources.arsc、res/**、AndroidManifest.xml、assets/**）：原样拷贝
```

原因：`resources.arsc` 若经 apktool 重建，索尼自带中文文案会出现乱码（实测发生过）。

### 2.2 Java 编译必须指定 UTF-8

```bash
java -jar ecj.jar -encoding UTF-8 ...
```

原因：不指定时 ecj 用平台默认编码（Windows 中文系统为 GBK）读取 UTF-8 源码，Toast 里的中文会被写成乱码常量（实测发生过）。

### 2.3 原生库必须 STORED + 页对齐

```python
zi2.compress_type = zipfile.ZIP_STORED
```
```bash
zipalign -p -f 4 merged.apk aligned.apk   # -p 是对 .so 做页对齐
```

原因：Android 11+ 要求 `extractNativeLibs=false` 时 `.so` 未压缩且 4KB 对齐，否则 `dlopen` 失败、App 启动即崩。

### 2.4 签名与安装

```bash
apksigner sign --min-sdk-version 31 --v1-signing-enabled false \
               --v2-signing-enabled true --v3-signing-enabled true ...
```

安装前**必须卸载原版**（签名不同，覆盖安装会报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。

### 2.5 不要修改索尼资源与包名

改包名会导致：
- 索尼的 `ConnectionController` 等组件按包名查找失效；
- 已保存偏好设置全部丢失；
- 无任何收益。

---

## 3. 每步的验证方式（不要跳过）

| 步骤 | 验证命令 | 期望 |
|---|---|---|
| 应用补丁 | `python patches/apply.py dec` | `OK: 14 files patched, 2 files created, all hashes verified.` |
| 反编译 | `ls dec/smali_classes2/com/sonymobile/extmonitorapp/` | 存在 `MonitorProFragment.smali` 等 |
| 补丁 | 每个补丁后 `grep` 锚点 | 能被 grep 到，且只有 1 处 |
| 回编译 | `apktool b` 输出 | `exit 0`，无 `W: Could not` 关键警告 |
| Java | `ecj` 输出 | `ecj=0` |
| dex | `d8` 输出 | `d8=0` |
| 合并 | 打印条目数 | 与原 APK 条目数 + 6（1 dex + 4 so + 1）大致吻合 |
| 对齐 | `zipalign -c -p 4 final.apk` | `exit 0` |
| 签名 | `apksigner verify --verbose` | `Verifies`，v2/v3 = true |

---

## 4. 产物自检（交付前必做）

1. **dex 中的中文常量正确**（用 Python 校验 UTF-8 字节，不要用控制台肉眼判断）：

```python
data = open("dex/classes3.dex", "rb").read()
assert "UVC 模式".encode("utf-8") in data
assert "妯".encode("utf-8") not in data          # 乱码特征字
```

2. **关键类存在**：

```bash
unzip -l final.apk | grep -E "classes[23]?\.dex|lib/arm64-v8a"
```

3. **反编译验证方法确实生效**（推荐 jadx）：

```bash
jadx --no-res --single-class com.sonymobile.extmonitorapp.uvc.UvcCamera2 -d out final.apk
grep -n "startStream" out/sources/com/sonymobile/extmonitorapp/uvc/UvcCamera2.java
```

---

## 5. 真机测试（详见 docs/04-testing.md）

最小闭环（缺一项不算完成）：

- [ ] 插卡出画面
- [ ] 录像 10 秒，回放有画面**且有声音**
- [ ] 波形/伪色/斑马纹有反应
- [ ] 录制中拔插 → 提示画面 → 插回恢复
- [ ] 切模式往返正常
- [ ] （若需推流）网页直播间能看到画面与声音

任一项失败 → 收集 `uvc_diag.txt`（`Android/data/com.sonymobile.extmonitorapp/files/`），对照 [docs/04-testing.md#诊断判读](docs/04-testing.md) 定位。

---

## 6. 失败时的排查顺序

按"证据链"由外到内，不要跳步：

1. **装不上** → 签名/ABI/minSdk（§2.3、§2.4）
2. **启动崩** → 用 `adb logcat | grep AndroidRuntime` 看首个异常；常见是 `UnsatisfiedLinkError`（so 未对齐）或 `ClassNotFoundException`（classes3.dex 未合并）
3. **无设备提示** → `uvc_diag.txt` 是否有 `ensurePreview ... device=false`：无则为 USB 枚举/权限；有则为设备识别逻辑
4. **有画面但功能异常** → 对照 docs/05-troubleshooting.md 的症状表
5. **需要改代码** → 改 `src/*.java` 后只需重跑第 [5]–[7] 步，不必重新反编译

---

## 7. 交付物清单

| 文件 | 说明 |
|---|---|
| `patches/manifest.json` + `apply.py` | 机器可应用补丁（行级替换 + sha256 校验） |
| `src/` | 3 个自研 Java 类 + 2 个新增 smali 类 |
| `docs/` | 本套文档 |
| 构建产物 | **由你本地构建**（本仓库不提供） |
| 测试记录 | 机型、Android 版本、`uvc_diag.txt` |
