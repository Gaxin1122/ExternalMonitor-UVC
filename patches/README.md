# patches · 机器可应用补丁

本目录让任意 AI Agent **无需手工比对 smali** 即可复现全部修改。

## 内容

| 文件 | 说明 |
|---|---|
| `manifest.json` | 14 个文件的 21 处行级替换 + 2 个新增文件的完整内容 + 每个文件的最终 sha256 |
| `new/*.smali` | 两个新增类（`UvcCamera2`、`UvcCapability`）的完整源码 |
| `apply.py` | 应用脚本，纯标准库，Windows / macOS / Linux 通用 |

## 用法

```bash
# 1) 反编译原版
apktool d -r -f -o dec orig.apk          # -r 跳过资源，本补丁只改 smali

# 2) 应用补丁（自动校验 sha256）
python patches/apply.py dec

# 3) 回编译
apktool b -o unsigned.apk dec
```

输出示例：

```
PATCH smali_classes2/com/sonymobile/extmonitorapp/MonitorProFragment.smali
...
NEW   smali_classes2/com/sonymobile/extmonitorapp/uvc/UvcCamera2.smali
OK: 14 files patched, 2 files created, all hashes verified.
```

其他模式：

```bash
python patches/apply.py dec --dry-run    # 只演练，不写盘
python patches/apply.py dec --verify     # 校验已打补丁的目录是否与预期一致
```

## 为什么用行级替换而不是文本锚点

smali 里有大量重复片段（`.locals 8`、`.end method`），文本锚点会命中多处。
`manifest.json` 因此记录**行号区间 + 替换内容**，并在替换后校验整文件 sha256：

- 位置精确，不存在歧义；
- 只要 sha256 匹配，就证明结果与作者手改的版本**逐字节一致**；
- 若原版 APK 版本不同，sha256 会不匹配并**立即报错**，而不是静默产生错误产物。

## 覆盖范围

| 类别 | 数量 |
|---|---|
| Sony 应用补丁 | 8 个文件 |
| pedro 录制框架补丁 | 4 个文件 |
| 新增 smali 类 | 2 个 |

具体改动点见 [../docs/03-patches.md](../docs/03-patches.md)。

## 注意

- 补丁**只含方法与代码**，不含任何 APK、dex 或原生库；
- 原生库与 `com.jiangdg.*` Java 封装需按 [../docs/02-build.md](../docs/02-build.md) 自行准备；
- 原版 APK 需自行从官方渠道获取。
