# HiCar 集成方案（第三种连接方式）

> 状态：计划中，尚未开始编码。目标版本排在 0.6.0；先用真机确认链路可用，再动 QPlay 的代码。

## 目标

在首页现有的 **CarLink（ICCOA）/ CarPlay** 之外，增加第三种连接方式 **HiCar**：
车机上装 QPlay 一个 APK，华为/荣耀手机用系统自带 HiCar 直接投屏，手机端零安装。

## 参考实现

[GGBondLab/OpenHC](https://github.com/GGBondLab/OpenHC) —— 开源的 HiCar **车机端**，Kotlin，AGPL-3.0
（与 QPlay 同许可证，可参考/移植，但需保留版权与来源声明）。

模块划分（`settings.gradle.kts`）：

- `core/auth`：HiCar 认证与连接码（首次配对码、免码回连）。
- `core/nearby`：蓝牙发现与配对（车机被手机发现、自动连接已配对手机）。
- `core/dmsdp`：HiCar 的 DMSDP 通道（设备发现、会话协商）。
- `core/hisight`：投屏通道（HiCar 的 HiSight 协议，视频/触控/音频）。
- `core/session`：会话状态机。
- `platform` / `tools`：车机适配与诊断工具。
- `app`：示例车机应用（首页、设置、投屏页）。

能力覆盖：有线（USB）与无线（车机开热点 / 车机自带热点 / 5 GHz 直连）三种无线拓扑、
连接码、自动连接、音频分轨（导航/音乐）、方向盘按键、多指触控。
已知限制（对 QPlay 有直接影响）：

- 无线「车机开热点」会断开原 Wi-Fi；「车机自带热点」要求车机热点开着且部分安卓 11+ 车机读不到网卡地址。
- 通话与车机麦克风未验证。
- 作者只在比亚迪安卓 10 车机 + 纯血鸿蒙手机上验证过。

## 集成策略（推荐）

把 OpenHC 的 `core/*` 作为**库模块**引入 QPlay，不直接搬它的 UI：

1. **传输层抽象**：QPlay 已有 `IccoaManager`（ICCOA）与 CarPlay 实现；为 HiCar 新增
   `HiCarManager`，对外暴露与 ICCOA 一致的接口面（start/stop/setSurface/sendTouch/
   状态流/音频回调），首页只多一个 `Transport.HICAR` 枚举。
2. **复用现有投屏页**：HiCar 与 ICCOA 一样输出到 `SurfaceView`，直接复用
   `IcocaProjectionActivity` 的 Surface 绑定、旋转跟随（`followCanvasOrientation`）、
   触控转发与断连退出逻辑；差异只在 Manager 实现。
3. **服务与权限**：HiCar 需要蓝牙（发现/配对）、位置（部分车机扫描）、USB（有线）、
   前台服务与悬浮窗（自动连接）。按需申请，避免影响 CarLink 现有权限路径。
4. **共存**：三种方式互斥启动（同一时刻只跑一个 Manager），HiCar 档同样要遵守
   「车机热点归用户」原则；OpenHC 的「自动打开车机热点」需要网络 ADB，QPlay 不采用。
5. **合规**：保留 OpenHC 的 LICENSE 与来源说明，新增文件头注明移植来源；README/关于页
   致谢补一行。

## 里程碑

- **M0（明天）**：真机验证。装 OpenHC 原版到车机，用 HiCar 手机走通有线/无线，
  抓 `logcat` 与连接码流程，确认车机型号、Android 版本、手机 HiCar 版本。
- **M1**：把 `core/auth` + `core/nearby` + `core/session` 编进 QPlay，只做发现与配对，
  不投屏；确认不影响 CarLink 广播。
- **M2**：接 `core/hisight` 有线链路，复用投屏页出画面、触控。
- **M3**：无线链路（先「车机自带热点」，再 5 GHz 直连），补齐旋转与分辨率上报。
- **M4**：音频分轨、方控、自动连接、设置页与首页第三档 UI。
- **M5**：与 ICCOA/CarPlay 的互斥、崩溃恢复、文档与发布。

## 明天测试清单

1. 车机：K20 Pro（Android 17，`192.168.5.3`）先装 OpenHC 官方包，确认能装、能起。
2. 手机：确认是华为/荣耀且系统设置里有 HiCar；记录型号与系统版本。
3. 有线：手机插车机 USB（关闭「USB 调试」），记录是否出现连接码、画面是否出。
4. 无线：分别试「车机开热点」「车机自带热点」；记录车机 Wi-Fi 是否被断开、热点名/密码要求。
5. 抓日志：`adb logcat -b all | grep -iE "hicar|hisight|dmsdp|openhc"`，连同车机型号一起留档，
   作为 M1 的输入。

## 风险

- HiCar 协议栈体量大（认证、DMSDP、HiSight、音频），移植不是「加一个 Activity」的量级；
  若 core 模块与 QPlay 的 AGP/Kotlin 版本差异大，需要先做一次独立编译验证。
- 无线拓扑与车机热点控制强相关，老车机（安卓 8 以下）可能只能走有线。
- 与 ICCOA 的 BLE 广播/蓝牙配对可能争用同一适配器，需要分时或分通道策略。

## 构建接线（已完成，2026-12-05）

- `third_party/openhc` 是 git submodule，固定在 `v0.3.0`（提交 `dedc7c8`）。
- `source/settings.gradle.kts` 用 `includeBuild("../third_party/openhc")` 以 composite build 引入，并把
  `com.qplay:openhc-platform` 替换成 `:platform` 项目。
- `source/build.gradle.kts` 的 AGP 对齐到 OpenHC 的 `8.11.1`（同一 Gradle 构建不允许两个 AGP 版本）；
  Kotlin 升到 `2.1.20`（OpenHC 的元数据版本，1.9 编译器读不了）。
- `source/app/build.gradle.kts` 依赖 `com.qplay:openhc-platform`；`AndroidManifest.xml` 用
  `tools:overrideLibrary="io.github.gcbond.openhc.platform"` 保住本应用 minSdk 16（HiCar 功能运行期需 API 23+）。
- **构建前置**：`third_party/openhc/local.properties` 写 `sdk.dir=D:/Android`（该文件被 submodule 的 .gitignore 忽略），
  或在环境里导出 `ANDROID_HOME=D:/Android`。
- 已验证 `./gradlew :app:assembleGithubDebug` 通过（OpenHC 的 core/platform 与本应用一起编译）。

## 有线接收链路（已完成，2026-12-05）

- `source/app/src/main/java/com/qplay/hicar/` 已移植 OpenHC app 侧的有线链路（`ConnectionController`、`ConnectionState`、
  `AudioOutput`/`AudioCapture`/`MicInput`、`MediaKeys`、`ReplugGate`、`UsbAutoConnect`、`ConnectionService` 等），
  core/platform 的 `io.github.gcbond.openhc.*` 依赖保持原样，不复制。
- 身份资产：从已装的 OpenHC 0.3.0 里取出 `assets/openhc-identity.json`，放进 QPlay 的 assets（已加入 `.gitignore`，
  不进公开仓库）。缺这个文件时页面会提示「缺少 HiCar 身份文件」。
- 清单：`HiCarActivity`、`ConnectionService`（connectedDevice 前台服务）、指向 `MainActivity` 的
  `UsbAttachAlias`（Huawei 4817 / Honor 13211 的 USB 过滤器）、`res/xml/usb_device_filter.xml`。
- 入口：连接设置页在两种无线方式之后新增「HiCar（USB 有线，实验）」卡片，按钮进入 `HiCarActivity`；
  该页负责 VPN 授权、状态提示、配对码、`ProjectionView` 投屏与触摸转发。
- 已实测（Redmi K20 Pro，`QPlay-0.5.5-debug`）：入口可进入、页面显示「请插上手机」、前台服务正常启动、
  已授权 VPN appop，未出现崩溃。**真正的 HiCar 会话还需要华为/荣耀手机插线实测**（用户 2026-12-06 提供）。

## 无线接收链路（已移植代码，UI 待接，2026-12-05）

- 已移植 OpenHC app 侧的无线子系统到 `com.qplay.hicar.wireless`：`WirelessController`（846+ 行）、`LePairing`/
  `LePairingSession`（BLE 配对与连接码）、`ReconnectBeacon`/`ReconnectPolicy`（回连广播）、`WirelessStartFlow`、
  `WirelessState`、`WifiRestore`、`BluetoothConnectionReceiver`、`WirelessService`（connectedDevice 前台服务）。
- 配套移植：`com.qplay.hicar.wifi`（`CarHotspotAuto`/`ScanPause`/`AdbHelper` 及 `app_process` 入口
  `HotspotSwitchMain.java`、`ScanSwitchMain.java`）、`com.qplay.hicar.startup`（开机静默连接 `BootStart`/
  `SilentConnect`/`BootStartReceiver`）、`WirelessPreferences`/`WirelessNetworkPreferences`/`ReconnectReminder`。
- 进程容器：新增 `com.qplay.hicar.HiCarApp`（抽象 Application），QPlay 的 `com.andrerinas.openheadunit.App`
  改为继承它，于是 `connection`/`wireless`/`scanPause`/`carHotspotAuto`/`uiVisibility` 与原有初始化共处一个进程；
  `HiCarHost` 改为从 `HiCarApp` 取调度器。`AndroidManifest.xml` 声明 `WirelessService`、
  `BootStartReceiver`（BOOT_COMPLETED，默认停用）、`BluetoothConnectionReceiver`（ACL_CONNECTED/DISCONNECTED）。
- 已编译并装机验证：`QPlay-0.5.5-debug` 启动正常、首页可进、`HiCarActivity` 正常；清单里三个组件均已注册。
- 未做：`HiCarActivity` 还没有「有线/无线」切换与无线状态面板（下一步），无线运行时权限（BLUETOOTH_SCAN/CONNECT/
  ADVERTISE、NEARBY_WIFI_DEVICES）也还没有在页面里请求；无线真机联调需要华为/荣耀手机。

## 无线 UI 与蓝牙地址（2026-12-05 晚）

- `HiCarActivity` 已改成双模式页：顶部「有线（USB）/无线（热点）」切换；无线模式负责运行时权限
  （`BLUETOOTH_SCAN/CONNECT/ADVERTISE`、`NEARBY_WIFI_DEVICES`，安卓 12L 及以下再加 `ACCESS_FINE_LOCATION`）、
  二维码（zxing `QRCodeWriter`，内容由 `WirelessController.state.qrCode` 给出）、连接码大字显示、阶段/步骤中文文案。
  同一套 `ProjectionView` 按模式转发触摸，解码器也按模式 attach，切换模式会先停掉另一种链路。
- **车机蓝牙地址**：无线握手要用车机本机真实蓝牙地址（手机扫码后按它回连）。`DeviceInfo.systemBluetoothAddress()`
  现在依次读 `Settings.Secure["bluetooth_address"]`、`persist.sys.bt_addr`、`persist.vehicle.bt.mac_addr`；
  Redmi K20 Pro 上普通应用读不到（Secure 返回 null，属性为空），页面会出现「填写车机蓝牙地址」按钮，
  手动填入 `AA:BB:CC:DD:EE:FF` 后保存到 `AppSettings.manualBluetoothAddress`，再点开始即可。
- 实测（K20 Pro，无 HiCar 手机）：进入无线模式 → 点开始 → 状态「用手机的 HiCar 扫描二维码」、显示二维码与 6 位连接码，
  日志确认 `[1] 广播：广播已开始`（GATT 服务 FE35/046A 已注册）、`状态 WAITING_FOR_SCAN`；点停止后广播正常收尾。
  当时本地热点没开成（`系统不让再开一个热点`，因为车机热点仍开着），这条只在手机认证通过后才影响网络建立，
  测试前应关掉车机自带热点或改用「车机热点」配置。
- 仍待真机：华为/荣耀手机扫码后的配对、认证、热点加入与投屏画面；`WirelessController` 的自动回连/开机静默连接
  默认关闭，暂不涉及。

## 车机热点模式修正与本地热点实测（2026-12-05 夜）

- **本地热点可用**：关掉车机自带热点后，在 K20 Pro 上点无线→开始，系统以 `AndroidShare` 为名在 `wlan2`
  起本地热点（2.4 GHz / 2412 MHz），日志 `热点：系统回话：热点开好了，留着等手机`；说明之前「手机连不上」
  不是热点起不来，而是测试时车机热点仍开着（系统不允许再开第二个热点），或选择了「车机自带热点」但热点没开/密码不符。
- **车机热点模式启动前预检**：`HiCarActivity.startWireless()` 在车机热点模式下先调
  `ApServiceInjector.resolveHotspotAddress()`；找不到热点网口地址就直接提示「没找到车机热点：请先在车机设置里打开热点，
  名称/密码要与「连接设置 → 车载热点」一致」，不再等手机认证后才失败。
- **热点名称/频段可见**：车机热点模式的提示会带上已保存的 SSID；新增「车机热点频段：2.4G / 5G（点此切换）」按钮，
  写入 `WirelessPreferences.carHotspotFiveGhz`（默认改为 2.4G，老车机多为 2.4G），切换后自动重启无线会话。
- 提示：手机能否自动加入由 HiCar 协议在 BLE 握手后下发 SSID/密码；非 HiCar 手机无法用这条链路，
  「手机连不上」要先确认 1) 车机热点确实开着 2) 名称密码与该热点实际值一致 3) 手机是支持 HiCar 的机型。

## 实机测试清单（HiCar 手机到手后照做）

前置：车机 K20 Pro 装 `com.qplay.app.debug`；手机为华为/荣耀且系统设置里有「HiCar」入口。

### A. 无线（车机热点 / 本地热点）
1. 车机先关掉「车载热点」或二选一：车机热点模式要求热点已开且名称/密码与「连接设置 → 车载热点」一致；
   本地热点模式则要求车机自带热点处于关闭状态（系统不允许同时开两个热点）。
2. 打开 QPlay → 首页「HiCar」或「设置 → 连接设置 → HiCar」→ 切到「无线（热点）」→ 点「开始连接」。
3. 车机蓝牙地址若未配置，点「填写车机蓝牙地址」填入（本机可用 `adb shell settings get secure bluetooth_address` 查看）。
4. 手机打开 HiCar → 扫码（或输入 6 位连接码）→ 手机上确认配对/信任 → 等待热点下发。
5. 预期日志（`adb logcat -s OpenHC-Wireless`）：
   - `[1] 广播：广播已开始`、`GATT 服务 FE35/046A 已加上`
   - `状态 WAITING_FOR_SCAN → CONNECTING`，出现 `PairingReady`、连接码校验
   - 认证通过后 `热点：系统回话：热点开好了`，随后 `WIFI_HANDSHAKE`、`DEVICE_SESSION`、`WAITING_PROJECTION`
   - 投屏开始后 `PROJECTING`，画面出现在 `HiCarActivity`
6. 失败对照：扫码无反应查广播/蓝牙地址；提示密码不正确查「车机热点名称/密码是否与实际一致」；
   `ERROR_INCOMPATIBLE_MODE` 说明车机热点仍开着（走本地热点时）。

### B. 有线（USB）
1. 数据线接车机 USB（数据口，非充电口）。
2. 手机弹「是否允许 QPlay 访问该 USB 设备」→ 允许；HiCar 侧再弹连接确认 → 允许（想免弹窗可在 HiCar 页打开「插线时不再弹窗」，
   之后每次插入仍需在系统框勾「默认使用」一次）。
3. 预期：自动进入 HiCar 页，`ConnectionService` 前台通知出现，状态走到 `PROJECTING`。
4. 失败对照：插线后停在 QPlay 首页说明 USB 过滤器别名没启用/没勾「默认使用」；授权后无画面查 `OpenHC-Connection` 日志里
   USB 网卡枚举与 `WIFI/DMSDP` 握手。

### C. 验收
- 有线、无线各投屏一次，触控可用，旋转（手机视频横/竖）页面跟随且画面不拉伸。
- `adb shell dumpsys package com.qplay.app.debug | grep versionName` = `0.5.5-debug`。

## 实测记录

### 2026-12-05 10:01 · 无线首次跑通

- 车机：Redmi K20 Pro（`com.qplay.app.debug` 0.5.5-debug，commit 6502588），车机自带热点，频段 2.4G。
- 手机：HUAWEI Mate 60 Pro（ALN-AL80），HarmonyOS 4.2.0.223(C00E215R10…)，HiCar 14.2.0.400。
- 结果：`状态 CONNECTING/NEGOTIATING_PROJECTION → PROJECTING`，`投屏开始：车机自己的 WiFi 没在搜`，画面投出、会话保持。
- **关键前置：手机必须先在系统蓝牙设置里与车机蓝牙配对。** 之前没有配对时，手机在认证握手应答后 40ms 直接回 `0x8080`（`errorCode=0x80000002`），日志表现为「认证失败（Peer(-2147483646)）」，与连接码无关。配对后同一流程一次通过。
- 结论：OpenHC 上游把「蓝牙已配对」当作隐式前提；QPlay 的无线引导里应明确提示这一点（待补 UI 文案）。

## 2026-12-05 晚 · 配置迁移与投屏方向校正

用户反馈五项问题，处理如下：

1. **回首页双高亮**：`HomeFragment.setupModeSelection()` 在 `hicarSelected` 为真时只走 `highlightHiCarButton(true)`，`highlightModeButton()` 也加了 `hicarSelected` 早退，避免 CarPlay 被 onResume 重新点亮。
2. **配置搬到设置页**：`fragment_home.xml` 的 HiCar 面板只保留提示、二维码、连接码、开始按钮；无线/有线、车机热点开关、频段、车机蓝牙地址改到「设置 → HiCar 连接」（`fragment_drive_settings.xml` + `DriveSettingsFragment`），仍持久化在 `openhc-wireless` / `openhc-settings`。
3. **默认车机热点**：`WirelessPreferences.carHotspot` 默认值改为 `true`（2.4G 频段默认）。
4. **频段显示**：设置页频段行改为短值 `2.4G` / `5G`，不再用整句，竖屏不截断。
5. **画面方向**：HiCar 投屏页新增 `applyContentRotation()`，当页面方向与视频宽高相反时把 `ProjectionView` 顺时针旋转 90° 并按 `max(w/h, h/w)` 放大填满。

验证：设置页四项可改且持久化（实测切 5G、切有线均写入 prefs）；首页 HiCar 面板只剩「提示 + 开始连接」，空闲时二维码/连接码隐藏；构建安装到 K20 Pro 成功。投屏 90° 校正需 HiCar 手机复测。
