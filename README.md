# DPCar

**DPCar** 是一个运行在 **Android 车机端** 的手机投屏接收端：把 CarLink（ICCOA CarLink，小米 CarWith / OPPO Car+ / vivo Jovi InCar）、HiCar、CarLife+、CarPlay 等手机原生车联能力接到车机大屏上。手机端不需要额外安装 App，不依赖浏览器，也不要求车机 root。

- 当前版本：**0.1.1**（versionCode 2）
- 应用 ID：`com.dpcar.app`
- 最低系统：Android 7.0+（minSdk 16 / targetSdk 36）
- 架构：arm64-v8a + armeabi-v7a
- 许可：AGPL-3.0（本仓库是 **QPlay 的修改版 / fork of QPlay**；见 [LICENSE](LICENSE)、[NOTICE](NOTICE)、[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 `licenses/`）

## 主要功能

- **四种车联方式**：CarLink（ICCOA CarLink，小米 / OPPO / vivo）、HiCar（OpenHC 协议栈）、CarLife+（USB 有线）、CarPlay（实验性）。
- **首页**：三栏 Bento 布局 —— 左侧模式卡、中间投屏状态（配对码 / HiCar 连接码 + 二维码、打开投屏 / 断开连接）、连接与画面设置卡、右侧车机 IP 与手机连接指南；支持 720×1280 竖屏单列布局。
- **设置**：设置根页 + 完整设置列表（基本 / 高级页签、左侧分类导航）、DPI、键位、深色模式、权限、关于、设备信息等子页；主题色、圆角、卡片全部统一为 DPCar 设计语言。
- **引导页**：11 步首次设置向导（欢迎/语言、安全提示、连接方式、显示、DPI、外观、自动化、定位、车型、权限、就绪）。
- **检查更新**：从本仓库 `nuking303/DPcar` 的 GitHub Releases 读取 `DPcar-<版本>.apk` 与 `DPcar-<版本>.apk.sha256`。

## 目录结构

```
source/                 Android 工程（Gradle / Kotlin DSL）
  app/                  主模块（UI、ICCOA/HiCar/CarLife/CarPlay 接入）
  contract/             投屏契约模块
  app/libs/             预置库（carlife-protobuf.jar、galaxy_lite.jar 等）；icar-sdk.dex 不入库（构建时本地注入）
  app/stubs/            ICCOA SDK 编译期存根
third_party/openhc/     OpenHC（HiCar 协议核心与平台层，以 composite build 引入）
docs/                   技术档案与各专题说明
licenses/               AGPL-3.0 / GPL-3.0 / LGPL-2.1 / Apache-2.0 / BouncyCastle / Leaflet BSD-2 全文
NOTICE / THIRD_PARTY_NOTICES.md   修改声明与第三方组件声明
```

## 构建

环境：JDK 17、Android SDK（platform 36 / build-tools 35.0.0）、Gradle Wrapper 8.13（随仓库）。

```bash
cd source
# 指定 Android SDK（或设置 ANDROID_HOME 环境变量）
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
# Linux / macOS: ./gradlew ; Windows: gradlew.bat
./gradlew :app:assembleGithubRelease --no-daemon
```

产物：`source/app/build/outputs/apk/github/release/DPcar-0.1.1.apk`。若 `source/app/libs/icar-sdk.dex` 存在，构建脚本会把它注入 `classesN.dex` 并按 `key.properties` 重签。

### 组件与许可说明

- 与上游 QPlay 的打包方式一致：`source/app/libs/icar-sdk.dex`（ICCOA CarLink 专有 SDK）**不在 git 仓库**（`*.dex` 被忽略），若构建机 `source/app/libs/` 下存在该文件则注入 `classesN.dex` 并重签；仓库直接构建也能成功（无 CarWith 支持）。
- `assets/offline-mfi/`（CarPlay 本地证书认证身份）、`assets/openhc-identity.json`（HiCar 连接参数）、厂商原生库 `libovmsink.so` / `libusbio.so`、`assets/byd-hud-icons/`（BYDMate，PolyForm Noncommercial 1.0.0）、Baidu CarLife 资源与预置 jar 均按上游方式保留，用于对应功能。
- 各组件许可与来源见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)；MFi 身份与厂商 SDK 授权风险提示见该文件 §2 与 `CARPLAY-STACK-NOTICE.txt`。

### 签名说明

仓库**不包含**发布签名文件（`source/key.properties`、`*.jks` 均已剔除）。自行构建请在 `source/` 下准备 `key.properties`：

```properties
storeFile=<keystore 文件名，放在 source/ 下>
storePassword=<密码>
keyAlias=<别名>
keyPassword=<密码>
```

没有发布会话密钥时可先构建 debug 包：`./gradlew :app:assembleGithubDebug`（applicationId 为 `com.dpcar.app.debug`）。

## 版本与发布约定（检查更新）

在 GitHub Releases 发布新版本时：

1. tag 使用 `v<版本号>`（例如 `v0.1.0`），版本号写入 `source/app/build.gradle.kts` 的 `versionName` / `versionCode`。
2. 上传 `DPcar-<版本号>.apk` 与 `DPcar-<版本号>.apk.sha256`（内容为 APK 的 SHA-256 十六进制串）。
3. 应用内「检查更新」通过 GitHub Releases API 读取这两个资产并校验 sha256 后安装。

## 许可与致谢

- **本项目（DPCar）**：GNU AGPL-3.0，是 **QPlay 0.8.4**（deku772，<https://github.com/deku772/QPlay>）的修改版（fork of QPlay）。
  修改声明见 [NOTICE](NOTICE)，各目录混合许可与第三方组件清单见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，许可证全文在 `licenses/`。
- 目录级许可：根目录与 `source/` 为 AGPL-3.0；`third_party/openhc/` 为 GPL-3.0-only（保留其 LICENSE 与 THIRD_PARTY_NOTICES）；
  `source/app/src/main/java/com/shilapi/xcertplay/**` 源自 DiPlay / xcertplay（GPL-3.0，逐文件已加版权/许可/修改头）；
  `source/app/src/main/java/com/baidu/**` 为 Baidu CarLife 车机端代码（Apache-2.0，Copyright 2017 The Baidu Authors）。
- 关于页（设置 → 关于）展示 AGPL-3.0 发布与无担保声明，并提供许可证与第三方声明链接。

## 问题反馈

GitHub Issues：<https://github.com/nuking303/DPcar/issues>
