# NOTICE

## 本仓库包含什么

- 修改方法文档（`README.md`、`AGENTS.md`、`docs/`）
- 自研源码（`src/`，Java 与 smali）
- 机器可应用的补丁数据（`patches/`）

## 本仓库**不**包含什么

- ❌ 索尼原版 APK 或任何修改后的 APK
- ❌ 任何 `.dex` 文件
- ❌ 任何原生库（`.so`）
- ❌ 任何从原版应用提取的资源、图标、字体

安装包需要使用者**自行获取原版**并按文档流程在本地构建。

## 原版应用

`External Monitor` 由 Sony Mobile Communications 开发，版权归其所有。
本项目仅为**互操作性研究**目的，提供在非索尼设备上使用同一界面的技术方法，
不包含、也不再分发原版应用本体。

官方获取渠道示例（请自行确认可用性）：
<https://www.apkmirror.com/apk/sony-mobile-communications/external-monitor/external-monitor-8-0-a-0-6-release/external-monitor-8-0-a-0-6-android-apk-download/>

## 第三方组件

| 组件 | 协议 | 说明 |
|---|---|---|
| AndroidUSBCamera（`com.jiangdg.*` + libuvc） | Apache-2.0 | 本仓库不包含其源码与二进制，使用需自行获取 |
| RootEncoder / pedro rtplibrary | Apache-2.0 | 原版应用内置，本仓库仅提供调用补丁 |
| libuvc | Apache-2.0 | UVC 用户态驱动 |
| libusb | LGPL-2.1 | USB 传输层 |
| libjpeg-turbo | BSD-3-Clause / IJG | MJPEG 解码 |

## 使用风险

- 修改后的应用为自签名，与原版签名不同，安装前必须卸载原版；
- 卸载原版会**丢失原版应用内的数据**（偏好设置、拍摄记录索引等）；
- 本方法不修改系统、不 root，但涉及 USB 设备访问，请自行确认设备与线材安全；
- 使用者自行承担一切后果。
