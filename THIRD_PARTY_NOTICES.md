# Third-Party Notices / 第三方组件声明

DPCar 0.1.0 以 **GNU AGPL-3.0** 发布，是 **QPlay 0.8.4**（deku772，https://github.com/deku772/QPlay，AGPL-3.0）
的修改版（fork）。许可证全文见 [licenses/AGPL-3.0.txt](licenses/AGPL-3.0.txt)，修改说明见 [NOTICE](NOTICE)。
本文件汇总随本仓库分发的第三方组件；对不同目录的混合许可，各部分分别适用其原许可。

## 1. 源代码级组件

| 组件 | 位置 | 许可 | 说明 |
|---|---|---|---|
| QPlay 0.8.4（上游） | 全仓库（改写自 QPlay） | AGPL-3.0 | 上游版权声明保留（含 `source/COPYRIGHT_MICHAEL_REID_GPLv3AFFERO.txt`） |
| OpenHC | `third_party/openhc/` | GPL-3.0-only | 协议栈；保留其 `LICENSE`、`docs/THIRD_PARTY_NOTICES.md` 与 `docs/licenses/`。GPLv3 与 AGPLv3 依 §13 组合；GPL 全文见 `licenses/GPL-3.0.txt` |
| DiPlay / xcertplay（CarPlay 协议栈） | `source/app/src/main/java/com/shilapi/xcertplay/**` | GPL-3.0 | 上游：https://github.com/shihabal3amri/DiPlay 、https://github.com/5415/xcertplay ；172 个移植文件已加来源/许可/修改头，聚合声明见 `source/app/src/main/assets/CARPLAY-STACK-NOTICE.txt` |
| Baidu CarLife 车机端协议代码 | `source/app/src/main/java/com/baidu/**`（70 个文件） | Apache-2.0 | Copyright 2017 The Baidu Authors；每个文件保留原许可头；文本见 `licenses/Apache-2.0.txt` |
| Baidu CarLife protobuf 生成类 | `source/app/libs/carlife-protobuf.jar` | Apache-2.0 | 由 Baidu CarLife 协议定义生成（`com.baidu.carlife.*`），供上面代码使用 |

## 2. 随包分发的二进制/资源

| 组件 | 位置 | 许可 / 性质 | 说明 |
|---|---|---|---|
| BouncyCastle（bcprov-jdk18on 1.78.1，Gradle 依赖） | 打包入 APK | Bouncy Castle License（MIT 风格） | 文本见 `licenses/BouncyCastle.txt` |
| libusb 1.0（`libusb1.0.so`，arm64-v8a / armeabi-v7a） | `source/app/src/main/jniLibs/` | LGPL-2.1-or-later | 动态链接；源码 https://github.com/libusb/libusb ；文本见 `licenses/LGPL-2.1.txt` |
| Leaflet 1.9.4（`leaflet.js` / `leaflet.css`） | `source/app/src/main/assets/leaflet/` | BSD-2-Clause | © 2010-2023 Volodymyr Agafonkin / CloudMade；文本见 `licenses/BSD-2-Clause-Leaflet.txt` |
| ICCOA 演示证书数据（`ccd.data`） | `source/app/src/main/assets/ccd.data` | 协议演示标识 | 解码后为「测试车机 / 0001 / 0001」演示证书（含 ICCOA 签名，无私钥），CarLink 广播声明车机型号用 |
| Baidu CarLife 帮助页资源（`assets/carlife/**`） | `source/app/src/main/assets/carlife/` | 随上游 Abandoned/CarLife 资源 | 上游 QPlay 原有资源，保留以维持 CarLife 功能 |
| UCar 回退图标（`ic_ucar_default.png`）、`galaxy_lite.jar`、`bcprov-jdk15-146.jar` | assets / libs | 随上游 QPlay 预置 | 上游原有预置，保留以维持功能与兼容（`galaxy_lite.jar` 供 ICCOA SDK 运行时可能的百度日志/安装接口类） |
| 厂商原生库 `libovmsink.so` / `libusbio.so`（arm64-v8a、armeabi-v7a） | `source/app/src/main/jniLibs/` | 厂商专有（ucarhusdk 编译） | 上游 QPlay 随包的分发方式保留，用于 HiCar/CarLink 有线解码与 USB 通道；授权条件以厂商 SDK 协议为准 |
| ICCOA CarLink SDK（`icar-sdk.dex`） | **不在仓库**；构建时若本地存在则注入 APK 的 `classesN.dex` | 厂商专有 | 与上游 QPlay 一致：仓库 `.gitignore` 忽略 `*.dex`；随包 APK 含该 dex，授权条件以 ICCOA SDK 协议为准 |
| 离线 MFi 配件身份（`assets/offline-mfi/certificate.p7b`、`identity.pk8`） | `source/app/src/main/assets/offline-mfi/` | 实验性第三方身份（DiPlay 公开发行包来源） | 上游 QPlay 随包；仅供实验/自用，对外分发存在法律风险（见 `CARPLAY-STACK-NOTICE.txt`），保留以支持 CarPlay 本地证书认证 |
| HiCar 连接参数（`assets/openhc-identity.json`） | `source/app/src/main/assets/openhc-identity.json` | 上游 OpenHC 约定不随源码发布 | 上游 QPlay 随包的真实 HiCar 身份参数；保留以支持 HiCar 连接；公开仓库时请自行评估是否改为构建期外部注入（`third_party/openhc/README.md` 支持 `openhc.identity.dir`） |
| BYDMate HUD 方向图标（`assets/byd-hud-icons/**`） | `source/app/src/main/assets/byd-hud-icons/` | PolyForm Noncommercial 1.0.0（Required Notice: Copyright AndyShaman） | 随目录保留 `LICENSE-BYDMate.txt` 与 `NOTICE.txt`；非商用许可与 AGPL 的差异请注意（不用于商业分发） |

## 3. Gradle / Maven 依赖（以各自 POM 声明为准，均为与 AGPL 兼容的宽松许可）

AndroidX / Jetpack（Apache-2.0）、Material Components（Apache-2.0）、Kotlin 标准库与 kotlinx.serialization（Apache-2.0）、
protobuf-java（BSD-3-Clause）、jMDNS（Apache-2.0）、ZXing core（Apache-2.0）、Glide（BSD-3-Clause / MIT）、
Shizuku API/Provider（Apache-2.0）、libsu（Apache-2.0）、Concentus（见其 Maven 声明）、BouncyCastle bcprov-jdk18on（Bouncy Castle License）。
完整坐标见 `source/app/build.gradle.kts` 与 `third_party/openhc/**/build.gradle.kts`。

## 4. DPCar 0.1.0 实际清理的内容

- 移除旧 QPlay 启动图标残留（`mipmap-*/ic_launcher_background.png`、`ic_launcher_foreground.png`、`drawable/da_launcher*.xml`，均无引用）。
- 移除旧发布/推广与 Gitee 交接文档：`docs/BUILD_HANDOVER.md`、`docs/发版流程.md`、`docs/推广文案-*.md`、`docs/releases/`（工作区备份 `cleanup-removed-assets/docs/`）。
- 保留：见 §2——MFi 身份、HiCar 身份、BYD 图标、厂商原生库、百度 CarLife 资源、`icar-sdk.dex`（本地注入）均按 QPlay 打包方式保留；备份副本同时留在工作区 `cleanup-removed-assets/`。

## 5. 交互界面法律声明

关于页（`AboutFragment`）展示：AGPL-3.0 发布、不提供任何担保、本仓库链接及 AGPL/THIRD_PARTY_NOTICES 链接。
各子页 GPL/AGPL 代码（OpenHC、DiPlay/xcertplay 移植文件）的来源与许可在源码头及本文件与 `licenses/` 中提供。
