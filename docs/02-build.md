# 02 · 构建环境与命令

## 2.1 工具链

| 工具 | 版本 | 说明 |
|---|---|---|
| JDK | Temurin 17.0.x | apktool / d8 / apksigner / ecj 都跑在 JVM 上 |
| apktool | 2.11.1 | 必须；低版本回编译资源会破坏 `resources.arsc` |
| ecj | 3.33 | Eclipse 编译器，可独立编译 Android Java |
| android.jar | platform-35 | 编译 classpath |
| d8 | build-tools 35 | 生成 dex |
| zipalign / apksigner | build-tools 35 | 对齐与签名 |
| jadx | 1.5.x | 反编译校验（可选但强烈建议） |
| Python | 3.10+ | 合并脚本 |

> Windows 下建议把工具集中放在 `tools/`，所有命令用绝对路径，避免 PATH 干扰。

---

## 2.2 反编译

```bash
java -jar apktool-cli-2.11.1.jar d -f -p framework -o dec orig.apk
```

若提示缺少 framework：

```bash
java -jar apktool-cli-2.11.1.jar if -p framework framework-res.apk
```

---

## 2.3 打补丁

补丁清单与精确锚点见 [03-patches.md](03-patches.md)。

新增类直接放入：

```
dec/smali_classes2/com/sonymobile/extmonitorapp/uvc/UvcCamera2.smali
dec/smali_classes2/com/sonymobile/extmonitorapp/uvc/UvcCapability.smali
```

---

## 2.4 回编译

**Windows 上必须重定向临时目录**，否则 apktool 可能因路径过长失败：

```bash
java -Djava.io.tmpdir=./tmp -Xmx4g -jar apktool-cli-2.11.1.jar b \
     -p framework -o work/unsigned.apk dec
```

---

## 2.5 编译自研 Java

```bash
# 生成源码清单
python - <<'PY'
import glob
files = []
for p in ("src/com/jiangdg", "src/androidx", "src/com/sonymobile"):
    files += glob.glob(p + "/**/*.java", recursive=True)
open("sources.txt", "w", encoding="ascii").write("\n".join(files))
print(len(files), "files")
PY

# 编译（-encoding UTF-8 不可省略）
java -jar ecj.jar -encoding UTF-8 -source 1.8 -target 1.8 -proc:none -nowarn \
     -classpath android.jar -d classes @sources.txt

# 生成 dex
find classes -name '*.class' > classes.txt
java -cp d8.jar com.android.tools.r8.D8 --min-api 31 --lib android.jar \
     --output dex @classes.txt
```

产物：`dex/classes.dex` → 合并时重命名为 `classes3.dex`。

---

## 2.6 合并 APK（最关键的一步）

```python
# assemble.py —— 完整可用版本
import zipfile, os

ORIG = "orig.apk"                 # 索尼原版
BUILT = "work/unsigned.apk"       # apktool 回编译产物（只为取 dex1/dex2）
UVC_DEX = "dex/classes.dex"       # 自研类
OUT = "work/merged.apk"
SO_DIR = "libs/arm64-v8a"
SO_NAMES = ["libUVCCamera.so", "libuvc.so", "libusb100.so", "libjpeg-turbo1500.so"]

with zipfile.ZipFile(BUILT) as zb:
    new_dex = {n: zb.read(n) for n in ("classes.dex", "classes2.dex")}

uvc_dex = open(UVC_DEX, "rb").read()
skip = {"META-INF/CERT.SF", "META-INF/CERT.RSA", "META-INF/MANIFEST.MF"}

with zipfile.ZipFile(ORIG) as zi, zipfile.ZipFile(OUT, "w", allowZip64=True) as zo:
    for info in zi.infolist():
        if info.filename in skip:
            continue
        data = zi.read(info.filename)
        ctype = info.compress_type
        if info.filename in new_dex:                 # 只替换这两个 dex
            data = new_dex[info.filename]
            ctype = zipfile.ZIP_DEFLATED
        zi2 = zipfile.ZipInfo(info.filename, date_time=info.date_time)
        zi2.compress_type = ctype
        zi2.external_attr = info.external_attr
        zo.writestr(zi2, data)

    # 新增 classes3.dex
    zi2 = zipfile.ZipInfo("classes3.dex", date_time=(2024, 1, 1, 0, 0, 0))
    zi2.compress_type = zipfile.ZIP_DEFLATED
    zo.writestr(zi2, uvc_dex)

    # 原生库：必须 STORED
    for so in SO_NAMES:
        with open(os.path.join(SO_DIR, so), "rb") as f:
            data = f.read()
        zi2 = zipfile.ZipInfo("lib/arm64-v8a/" + so, date_time=(2024, 1, 1, 0, 0, 0))
        zi2.compress_type = zipfile.ZIP_STORED
        zo.writestr(zi2, data)
```

要点：

| 要点 | 原因 |
|---|---|
| 只替换 `classes*.dex` | `resources.arsc` 必须保持原样，否则中文乱码 |
| `.so` 用 `ZIP_STORED` | Android 11+ 不允许压缩的原生库 |
| 条目顺序与时间戳沿用原 APK | 减少差异化，规避某些校验 |

---

## 2.7 对齐与签名

```bash
zipalign -p -f 4 work/merged.apk work/aligned.apk

apksigner sign \
  --key key.pk8 --cert cert.der \
  --min-sdk-version 31 \
  --v1-signing-enabled false \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out final.apk work/aligned.apk

apksigner verify --verbose final.apk     # 期望 Verifies
zipalign -c -p 4 final.apk               # 期望 exit 0
```

生成密钥（一次即可）：

```bash
keytool -genkeypair -keystore my.keystore -alias extmon \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass 123456 -keypass 123456 -dname "CN=ExtMonitorPatch"

# 导出 pk8 + der（apksigner 需要）
keytool -importkeystore -srckeystore my.keystore -destkeystore my.p12 \
        -deststoretype PKCS12 -srcalias extmon -destalias extmon \
        -srckeypass 123456 -destkeypass 123456 -storepass 123456
openssl pkcs12 -in my.p12 -nodes -nocerts -out key.pem -passin pass:123456
openssl pkcs8 -topk8 -nocrypt -in key.pem -out key.pk8
openssl req -in <(openssl x509 -in cert.pem) -noout 2>/dev/null || true
openssl pkcs12 -in my.p12 -nokeys -clcerts -out cert.pem -passin pass:123456
openssl x509 -in cert.pem -outform DER -out cert.der
```

---

## 2.8 产物校验清单

```bash
# 1) 签名
apksigner verify --verbose final.apk        # Verifies / v2 true / v3 true

# 2) 对齐
zipalign -c -p 4 final.apk; echo $?          # 0

# 3) 结构
unzip -l final.apk | grep -E "classes3\.dex|arm64-v8a"
# 期望：classes3.dex 存在；4 个 .so 都在

# 4) 关键方法真的编进去了（jadx）
jadx --no-res --single-class com.sonymobile.extmonitorapp.uvc.UvcCamera2 -d out final.apk
grep -n "startStream" out/sources/com/sonymobile/extmonitorapp/uvc/UvcCamera2.java

# 5) 中文常量没被编译坏（Python 校验，别用控制台看）
python - <<'PY'
data = open("dex/classes.dex", "rb").read()
for s in ("UVC 模式", "请允许 USB", "预览已启动"):
    print(s, "FOUND" if s.encode("utf-8") in data else "MISSING")
PY
```

---

## 2.9 常见构建报错

| 报错 | 原因 | 解决 |
|---|---|---|
| `Could not find framework` | 未安装 framework-res | `apktool if framework-res.apk` |
| `brut.androlib.exception.AndrolibException: could not exec aapt` | aapt 缺失 | 使用 apktool 2.11.1 自带 aapt |
| `路径过长` / `No such file` | Windows 临时目录 | `-Djava.io.tmpdir=./tmp` |
| `Program type already present` | d8 重复类 | 检查 `classes.txt` 是否重复 |
| `INSTALL_FAILED_NO_MATCHING_ABIS` | 目标机非 arm64 | 重新编译对应 ABI 的 `.so` |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 与原版签名冲突 | 先卸载原版 |
| App 启动即崩，`UnsatisfiedLinkError` | `.so` 被压缩或未对齐 | 检查 `ZIP_STORED` + `zipalign -p 4` |
