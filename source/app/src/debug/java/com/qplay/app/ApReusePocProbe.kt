package com.qplay.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.util.Log

/**
 * AP 通道改造 POC 探针（仅 debug 变体存在，release 不含本类）。
 *
 * 用途：在 **Android 14 平板**上先跑一遍方案 R3 里设备无关的判据，给车机测试探路。
 * 全程只读 —— 不调 startTethering、不写任何热点配置。
 *
 * 与车机（Android 10 / API 29）的差异边界，读结果时必须记住：
 * - E1 反射可用性（hidden API 管控按 targetSdk 36 判）→ 平板结论基本同构，但需车机复核；
 * - D-A2 selfCheck（同一份 icar-sdk.dex）→ 结论直接适用于车机；
 * - E2/E3 reuse 命中（API 34 走 newStartSoftAp，API 29 走 oldStartSoftAp）→ **平板测不了**。
 *
 * 触发：adb shell am broadcast -n com.qplay.app.debug/com.qplay.app.ApReusePocProbe
 * 查看：adb logcat -s ApReusePoc
 */
class ApReusePocProbe : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            try {
                run(app)
            } catch (t: Throwable) {
                Log.e(TAG, "POC 探针异常: $t")
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun run(ctx: Context) {
        Log.i(TAG, "========== AP 复用 POC 开始 ==========")
        val wm = ctx.getSystemService(Context.WIFI_SERVICE) as WifiManager

        // E1（最高优先级）：getWifiApState 反射可用性 → 决定支线 A 生死
        probe("E1 getWifiApState") {
            val state = WifiManager::class.java.getMethod("getWifiApState").invoke(wm) as Int
            "OK state=$state（13=ENABLED）"
        }
        probe("E1b isWifiApEnabled") {
            val on = WifiManager::class.java.getMethod("isWifiApEnabled").invoke(wm) as Boolean
            "OK enabled=$on"
        }

        // E3 前提：getWifiApConfiguration —— SDK reuse 判定里 actualSsid 的来源
        probe("E3 getWifiApConfiguration") {
            val cfg = WifiManager::class.java.getMethod("getWifiApConfiguration")
                .invoke(wm) as? WifiConfiguration
            // apBand 是 hidden 字段，编译桩没有 → 反射读；只出 SSID 与频段，不出密码
            val band = try {
                WifiConfiguration::class.java.getField("apBand").get(cfg)
            } catch (t: Throwable) {
                "读不到($t)"
            }
            "OK ssid=${cfg?.SSID ?: "null"} apBand=$band"
        }

        // D-A2：bind 真实 WifiApService → this$0 外层实例 → 注入器自检（只读，不注入）
        val backend = IccoaWifiApBackend(ctx) { m -> Log.i(TAG, m) }
        try {
            val binder = backend.acquireBinder()
            if (binder == null) {
                Log.i(TAG, "D-A2 binder 不可用（bind 失败或 5s 超时）")
            } else {
                Log.i(TAG, "D-A2 binder=${binder.javaClass.name}")
                val inj = ApServiceInjector(backend, { m -> Log.i(TAG, m) })
                val outer = inj.findOuterService(binder)
                if (outer == null) {
                    Log.i(TAG, "D-A2 外层实例不可达（this$0 匹配失败）")
                } else {
                    Log.i(TAG, "D-A2 外层实例=${outer.javaClass.name}")
                    val reason = inj.selfCheck(outer)
                    Log.i(TAG, "D-A2 selfCheck=${reason ?: "✅ 7 字段 + notifyOnApCreated 全部可解析"}")
                    // 现值快照（预期全 null/false：平板上 SDK 尚未走 AP 通道）
                    dumpField(outer, ApReuseRefs.F_SSID)
                    dumpPassLen(outer)
                    dumpField(outer, ApReuseRefs.F_CHANNEL)
                    dumpField(outer, ApReuseRefs.F_IS_SYSTEM_AP)
                    dumpField(outer, ApReuseRefs.F_AP_INFO_NOTIFIER)
                }
            }
        } finally {
            backend.release()
        }

        Log.i(TAG, "========== AP 复用 POC 结束 ==========")
    }

    private inline fun probe(name: String, block: () -> String) {
        try {
            Log.i(TAG, "$name → ${block()}")
        } catch (t: Throwable) {
            Log.i(TAG, "$name → ❌ FAIL: $t")
            // 反射失败要看真凶：InvocationTargetException 的 cause 才是 SDK/框架抛的原始异常
            val cause = (t as? java.lang.reflect.InvocationTargetException)?.cause ?: t
            Log.i(TAG, "$name → 真凶: $cause")
            Log.i(TAG, "$name → 堆栈: ${Log.getStackTraceString(cause)}")
        }
    }

    private fun dumpField(outer: Any, name: String) {
        try {
            var f: java.lang.reflect.Field? = null
            var c: Class<*>? = outer.javaClass
            while (c != null && f == null) {
                f = try {
                    c.getDeclaredField(name)
                } catch (_: NoSuchFieldException) {
                    null
                }
                c = c.superclass
            }
            if (f == null) {
                Log.i(TAG, "字段快照 $name → 不存在")
                return
            }
            f.isAccessible = true
            Log.i(TAG, "字段快照 $name → ${f.get(outer)}")
        } catch (t: Throwable) {
            Log.i(TAG, "字段快照 $name → 读取失败: $t")
        }
    }

    private fun dumpPassLen(outer: Any) {
        try {
            val f = outer.javaClass.getDeclaredField(ApReuseRefs.F_PASSPHRASE)
            f.isAccessible = true
            val v = f.get(outer) as? String
            // 安全红线：密码只出长度
            Log.i(TAG, "字段快照 ${ApReuseRefs.F_PASSPHRASE} → len=${v?.length ?: -1}")
        } catch (t: Throwable) {
            Log.i(TAG, "字段快照 ${ApReuseRefs.F_PASSPHRASE} → 读取失败: $t")
        }
    }

    private companion object {
        const val TAG = "ApReusePoc"
    }
}
