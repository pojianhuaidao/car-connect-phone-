package com.andrerinas.openheadunit.utils

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaCodecList
import android.net.wifi.WifiManager
import android.os.Build
import java.io.File
import java.net.NetworkInterface

/**
 * CarPlay 接收端能力自检（2026-12-03）。
 *
 * ## 为什么必须有这个东西
 *
 * CarPlay 车机侧（Head Unit / receiver）不是「写个 socket 就能连」的协议：
 *
 *   1. iPhone 插上 USB 后先走 **iAP2 识别**，问我方是哪类配件；
 *   2. 车机必须出示一套 **Apple MFi 签发的设备证书 + 私钥**，对 iPhone 下发的
 *      challenge 做 ECDSA-P256 签名（MFi Authentication Coprocessor 2.0C / BAA 流程）；
 *   3. 认证通过后 iPhone 才把自己枚举成 **NCM 网卡**，在网卡上跑 AirPlay 私有信令，
 *      视频走 H.264（MFi-SAP 加密），触控/音频走独立通道。
 *
 * 也就是说：**没有可用的 MFi 认证源，协议栈第一跳就过不去** —— 这不是能靠代码绕开的
 * 逻辑判断，是 iPhone 侧做的密码学校验。市面上 CarUp 那类 5.8MB 的「免硬件 CarPlay」
 * 工具，要么内置了一套泄露/自签的 P-256 证书赌 iPhone 的宽容度，要么外挂 MFi 芯片
 * （CH341 USB 桥接是改装车机最常见的做法）。开源对标实现见 github.com/5415/xcertplay，
 * 它把 LOCAL（离线证书）/ USB_CH341 / I2C / REMOTE（远程签名服务）四种 MFi 后端
 * 全部抽象成同一个 MfiAuthenticationClient 接口。
 *
 * 所以本类不做「假装能连」，只做一件事：**把本机缺的每一项列出来**，让用户知道
 * 卡在哪一步、补什么硬件。检测结果只读系统属性，不改任何状态。
 */
object CarPlayDiagnostics {

    enum class Status { OK, MISSING, UNKNOWN }

    data class Item(
        val name: String,
        val status: Status,
        val detail: String,
        /** 该项为 MISSING 时的补救动作；OK 时为空。 */
        val fix: String = "",
    ) {
        fun line(): String = when (status) {
            Status.OK -> "✓ $name —— $detail"
            Status.MISSING -> "✗ $name —— $detail" + if (fix.isNotEmpty()) "\n    → $fix" else ""
            Status.UNKNOWN -> "? $name —— $detail"
        }
    }

    /**
     * 跑一遍全部检测。纯读操作，可在主线程调用（总耗时 < 100ms）。
     */
    fun run(context: Context): List<Item> = buildList {
        add(usbHost(context))
        add(mfiChip(context))
        add(mfiCertificates(context))
        add(iap2Stack())
        add(usbBluetooth(context))
        add(wifiAp(context))
        add(ncmInterface())
        add(h264Decoder())
    }

    fun summary(items: List<Item>): String {
        val ok = items.count { it.status == Status.OK }
        val missing = items.count { it.status == Status.MISSING }
        return "通过 $ok / ${items.size}" + if (missing > 0) "，缺 $missing 项" else "，齐了"
    }

    // ---------------------------------------------------------------- 单项检测

    private fun usbHost(context: Context): Item {
        val has = context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)
        return if (has) {
            Item("USB Host（主机模式）", Status.OK, "车机可作 USB 主机，能枚举 iPhone")
        } else {
            Item(
                "USB Host（主机模式）", Status.MISSING,
                "系统未声明 android.hardware.usb.host",
                "该 USB 口只能做从设备（充电/被读取），换一个数据口或换车机",
            )
        }
    }

    /**
     * MFi 认证源。
     *
     * 2026-12-03 更正：**不是只有硬件芯片这一条路**。芯片做的是 `sign(privkey, digest)`，
     * 私钥能被软件加载就完全等价。`CarPlayMfi` 里已经把 assets 的 Apple 配件证书
     * （Carlinkit 固件恢复的那套身份，DiPlay/xcertplay 同源）装成软件认证器，
     * 所以这里优先看软件认证器，其次才是物理芯片。
     */
    private fun mfiSource(context: Context): Item? = null

    private fun mfiChip(context: Context): Item {
        // 先看软件认证器：能用就直接算通过，不必再管有没有芯片。
        val soft = CarPlayMfi.prepare(context)
        if (soft.ready) {
            return Item(
                "MFi 认证（软件模拟）", Status.OK,
                soft.detail,
            )
        }

        val dev = File("/dev")
        val i2cNodes = runCatching {
            dev.listFiles { f -> f.name.startsWith("i2c-") }?.map { it.name } ?: emptyList()
        }.getOrDefault(emptyList())
        val ean = File("/dev/mfi-ean").exists()
        val ttyUsb = runCatching {
            dev.listFiles { f -> f.name.matches(Regex("ttyUSB\\d+")) }?.map { it.name } ?: emptyList()
        }.getOrDefault(emptyList())

        return when {
            ean -> Item("MFi 认证芯片", Status.OK, "检测到 /dev/mfi-ean（苹果 EAN 通道）")
            i2cNodes.isNotEmpty() -> Item(
                "MFi 认证", Status.UNKNOWN,
                "软件认证器不可用（${soft.detail}）；有 I2C 总线 ${i2cNodes.joinToString(",")}，" +
                    "但非 root 读不到 0x10/0x11 寄存器",
            )
            ttyUsb.isNotEmpty() -> Item(
                "MFi 认证", Status.UNKNOWN,
                "软件认证器不可用（${soft.detail}）；检测到 USB 串口 ${ttyUsb.joinToString(",")}，" +
                    "可能是 CH341 桥接的 MFi 芯片",
            )
            else -> Item(
                "MFi 认证", Status.MISSING,
                "软件认证器不可用（${soft.detail}），也没有任何物理认证芯片",
                "确认 assets/offline-mfi/ 下的 certificate.p7b 与 identity.pk8 存在且配对",
            )
        }
    }

    /** 凭据落盘状态（软件认证器的前置条件）。 */
    private fun mfiCertificates(context: Context): Item {
        val r = CarPlayMfi.prepare(context)
        return if (r.ready) {
            Item("MFi 设备证书", Status.OK, "已装载 ${r.certificateBytes} B 证书，私钥与证书配对校验通过")
        } else {
            Item("MFi 设备证书", Status.MISSING, r.detail)
        }
    }

    /**
     * iAP2 / AirPlay 协议栈（2026-12-03 起是本 APK 自带的纯 Kotlin 实现）。
     *
     * 之前这一项查的是系统有没有 `libiap2.so`。现在协议栈已经并进来了
     * （`com.shilapi.xcertplay.iap2` / `.airplay`，GPL-3.0），直接探类是否加载成功，
     * 比查系统库有意义 —— 系统库从来就没指望过。
     */
    private fun iap2Stack(): Item {
        val crypto = runCatching {
            Class.forName("com.shilapi.xcertplay.airplay.AirPlayCrypto")
        }.isSuccess
        val iap2 = runCatching {
            Class.forName("com.shilapi.xcertplay.iap2.session.Iap2Session")
        }.isSuccess
        val mfi = runCatching {
            Class.forName("com.shilapi.xcertplay.mfi.LocalMfiAuthenticationClient")
        }.isSuccess
        return when {
            crypto && iap2 && mfi -> Item(
                "iAP2 / AirPlay 协议栈", Status.OK,
                "内置纯 Kotlin 实现已加载（AirPlay 加密 + iAP2 会话 + 软件 MFi）",
            )
            else -> Item(
                "iAP2 / AirPlay 协议栈", Status.MISSING,
                "内置协议栈加载失败：crypto=$crypto iap2=$iap2 mfi=$mfi",
                "检查 app 模块是否打进了 com.shilapi.xcertplay 源码与 bouncycastle 依赖",
            )
        }
    }

    private fun usbBluetooth(context: Context): Item {
        val adapter = runCatching { BluetoothAdapter.getDefaultAdapter() }.getOrNull()
        val hasFeature = context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
        return when {
            adapter == null && !hasFeature -> Item(
                "蓝牙（无线 CarPlay 必需）", Status.MISSING,
                "系统无蓝牙适配器",
                "外插 CSR8510 等 USB 蓝牙适配器，或只做有线 CarPlay",
            )
            adapter == null -> Item(
                "蓝牙（无线 CarPlay 必需）", Status.MISSING,
                "系统声明了蓝牙特性但取不到 adapter（模块未加载）",
                "检查蓝牙固件 / 换 USB 蓝牙适配器",
            )
            !adapter.isEnabled -> Item(
                "蓝牙（无线 CarPlay 必需）", Status.UNKNOWN,
                "蓝牙存在但当前是关闭的",
                "打开蓝牙再测",
            )
            else -> Item("蓝牙（无线 CarPlay 必需）", Status.OK, "已开启（${adapter.name}）")
        }
    }

    private fun wifiAp(context: Context): Item {
        val wm = runCatching {
            context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        }.getOrNull() ?: return Item("Wi-Fi 热点（无线 CarPlay 必需）", Status.MISSING, "取不到 WifiManager")

        // isWifiApEnabled 是隐藏 API，只能反射；拿不到就按 UNKNOWN 处理。
        val apOn = runCatching {
            WifiManager::class.java.getMethod("isWifiApEnabled").invoke(wm) as Boolean
        }.getOrNull()

        return when {
            apOn == true -> Item("Wi-Fi 热点（无线 CarPlay 必需）", Status.OK, "热点已开启")
            apOn == false -> Item(
                "Wi-Fi 热点（无线 CarPlay 必需）", Status.UNKNOWN,
                "热点当前关闭（反射调用可用，说明 ROM 支持 AP 模式）",
                "无线 CarPlay 时需由 App 拉起热点",
            )
            else -> Item(
                "Wi-Fi 热点（无线 CarPlay 必需）", Status.UNKNOWN,
                "反射 isWifiApEnabled 失败，无法确认 AP 能力",
                "在系统设置里手动开一次热点；能开就说明支持",
            )
        }
    }

    /** iPhone 认证通过后会把 USB 枚举成 NCM/RNDIS 网卡，这里是它落地后的样子。 */
    private fun ncmInterface(): Item {
        val names = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList()?.map { it.name } ?: emptyList()
        }.getOrDefault(emptyList())
        val hit = names.firstOrNull {
            it.startsWith("usb") || it.startsWith("rndis") || it.startsWith("ncm") || it == "eth1"
        }
        return if (hit != null) {
            Item("NCM 网卡通道", Status.OK, "已有 $hit（iPhone 或 USB 网卡已就位）")
        } else {
            Item(
                "NCM 网卡通道", Status.UNKNOWN,
                "当前没有 usb*/rndis*/ncm* 网卡（正常 —— 认证通过后才会出现）",
            )
        }
    }

    private fun h264Decoder(): Item {
        val has = runCatching {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals("video/avc", true) }
            }
        }.getOrDefault(false)
        return if (has) {
            Item("H.264 解码器", Status.OK, "有硬/软解 video/avc，可接 CarPlay 视频流")
        } else {
            Item("H.264 解码器", Status.MISSING, "系统无 video/avc 解码器", "无法解 CarPlay 画面")
        }
    }

    /** 一句话结论：能不能指望在这台机器上真起 CarPlay 会话。 */
    fun verdict(items: List<Item>): String {
        val mfiMissing = items.any { it.name.startsWith("MFi") && it.status == Status.MISSING }
        val usbOk = items.any { it.name.startsWith("USB Host") && it.status == Status.OK }
        return when {
            !usbOk -> "这台车机的 USB 口做不了主机，CarPlay 走不通。"
            mfiMissing -> "缺 MFi 认证源 —— 这是硬门槛，补上芯片/证书之前，CarPlay 会话建不起来。"
            else -> "硬件前置基本齐了，可以按有线 → 无线顺序试建链。"
        }
    }
}
