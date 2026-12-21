package com.andrerinas.openheadunit.connection

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.andrerinas.openheadunit.utils.AppLog
import com.qplay.app.AdvertiseAction
import com.qplay.app.AdvertiseGate
import com.andrerinas.openheadunit.utils.Settings
import com.qplay.app.ApReusePolicy
import com.qplay.app.ApReusePrefs
import com.qplay.app.ApServiceInjector
import com.qplay.app.CarHotspotStatus
import com.qplay.app.HotspotState
import com.qplay.app.LinkMode

/**
 * 热点闸的「设备侧」：探测热点、记住用户跳过的决定、监听热点开关广播。
 *
 * 分工：判定规则在 [AdvertiseGate]（纯函数），界面阶段与提示在 [IcocaBridge] 与主屏，这里只和
 * 系统打交道 —— 反射读状态、收 `WIFI_AP_STATE_CHANGED`，把「热点没了 / 回来了」翻译成回调。
 *
 * 之所以还要一条广播：广播闸只在「正要发广播」时判定，而热点是用户随时会关的。关掉的那一刻
 * 没有广播请求在跑，光靠闸永远不会察觉 —— 车机会一直对外广播，手机扫到、连上、然后死在入网。
 */
class HotspotAdvertiseGate(
    private val context: Context,
    /** 当前建链方式是否「车载热点」。由 bridge 从 IccoaManager 读，避免两处各读一份偏好。 */
    private val apTransport: () -> Boolean,
    /** 运行中热点被关掉（广播驱动）。 */
    private val onHotspotLost: () -> Unit,
    /** 热点重新打开（广播驱动）。 */
    private val onHotspotRestored: () -> Unit,
) {

    @Volatile
    private var bypassed = false

    @Volatile
    private var watching = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // 粘性广播可能在注册那一刻同步回调；任何异常都不能把进程带走。
            runCatching {
                if (intent.action != CarHotspotStatus.STICKY_ACTION) return
                // P2P 模式与热点无关（反而是「热点开着」才会抢射频），这里一律不参与。
                if (!apTransport()) return
                val raw = intent.getIntExtra(CarHotspotStatus.STICKY_EXTRA, -1)
                when (CarHotspotStatus.fromRawState(raw)) {
                    HotspotState.DISABLED -> if (!bypassed) onHotspotLost()
                    HotspotState.ENABLED -> onHotspotRestored()
                    // ENABLING/DISABLING 之类的过渡态：不抢跑，等终态广播。
                    HotspotState.UNKNOWN -> Unit
                }
            }.onFailure { AppLog.w("ICCOA: 处理热点状态广播异常：$it") }
        }
    }

    /** 用户选择「仍然继续」：本进程内不再拦（也不因热点被关而停播）。 */
    fun bypass() {
        bypassed = true
        AppLog.w("ICCOA: 用户跳过热点检查 —— 之后不再拦截广播")
    }

    /**
     * 当前拦截原因：null = 放行；否则是 [HotspotBlock] 里的一种。
     *
     * <p>判定顺序（2026-12-05）：先看凭据是否配好 —— 没配好时先把用户引到「连接设置」填名称/密码，
     * 而不是让他去系统设置里反复开关热点；凭据齐了再看热点是否真的开着。
     */
    fun blockedReason(): HotspotBlock? {
        if (bypassed || !apTransport()) return null
        if (!credentialsReady()) {
            AppLog.w("ICCOA: 车载热点模式但热点名称/密码未配置 → 本次不广播")
            return HotspotBlock.Credentials
        }
        val hotspot = effectiveState()
        val action = AdvertiseGate.decide(LinkMode.CAR_HOTSPOT, hotspot, bypassed = false)
        if (action == AdvertiseAction.ALLOW) return null
        return if (hotspot == HotspotState.UNKNOWN) HotspotBlock.Unknown else HotspotBlock.Off
    }

    /**
     * 连接设置里的热点名称/密码是否可用。
     *
     * 口径与注入器一致（`ApReusePolicy.isValidSsid/isValidPassphrase`）：名称 1..32 字节、
     * 密码 8..63 位可打印 ASCII。名字短于 9 字节也要放行（老车机常用 `iCAR03` 这类短名）。
     */
    private fun credentialsReady(): Boolean {
        val settings = Settings(context)
        val settingsOk = ApReusePolicy.isValidSsid(settings.hotspotSsid) &&
            ApReusePolicy.isValidPassphrase(settings.hotspotPassword)
        // 注入器读的是 ApReusePrefs 那一份（SDK 只认它），连接设置界面读的是 Settings 那一份。
        // 两处必须都有效：只改一处（旧版本备份恢复、手改 prefs）会出现「界面有值、手机却收不到凭据」。
        val reuseOk = ApReusePolicy.isValidSsid(ApReusePrefs.ssid(context)) &&
            ApReusePolicy.isValidPassphrase(ApReusePrefs.password(context))
        return settingsOk && reuseOk
    }

    /**
     * 可信的热点状态（2026-12-05）。
     *
     * <p>系统返回 13 并不代表热点真的开着：本机 MIUI 在热点从未启动时也报 13，而 SDK 又拿这个
     * 13 走了「复用已有热点」分支，于是手机被引导去连一个不存在的热点 —— 或者更糟，用注入器
     * 扫到的 STA 地址从家用局域网连上来。所以「已开启」必须同时满足：存在**真实**的 AP 网口
     * 地址（且不是当前 STA 的地址）。不满足就按未开启引导用户去系统设置里开热点。
     */
    private fun effectiveState(): HotspotState {
        val probed = CarHotspotStatus.probe(context)
        if (probed != HotspotState.ENABLED) return probed
        val real = ApServiceInjector.resolveHotspotAddress(context) != null
        if (!real) {
            AppLog.w("ICCOA: 系统报告热点已开启，但找不到 AP 网口地址 → 按未开启处理")
            return HotspotState.DISABLED
        }
        return probed
    }

    /**
     * 开始监听热点状态（幂等）。
     *
     * 不放在构造里：注册粘性广播可能立刻回调，那时持有者的字段还没初始化完。
     */
    fun startWatching() {
        if (watching) return
        watching = true
        runCatching {
            context.registerReceiver(receiver, IntentFilter(CarHotspotStatus.STICKY_ACTION))
        }.onFailure {
            watching = false
            AppLog.w("ICCOA: 注册热点状态广播失败：$it")
        }
    }
}
