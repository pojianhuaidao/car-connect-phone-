package com.qplay.app

import com.qplay.app.ApInjectResult.Degraded
import com.qplay.app.ApInjectResult.Injected
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 注入器的 JVM 行为矩阵（方案 D-A2 / D-C1 用例组 2）。
 * 真实反射路径靠车机 V3/V7 验证；这里用字段级仿真类钉住：降级完整性、注入语义、幂等。
 */
class ApServiceInjectorTest {

    private val fakeAddr = "192.168.43.1" to "aa:bb:cc:dd:ee:ff"
    private val cfg = ApReuseConfig(ssid = "MiCar-Hotspot", password = "12345678", channel = 36)

    private class FakeBackend(private val binder: Any?) : ApServiceBackend {
        override fun acquireBinder(): Any? = binder
    }

    private fun injector(binder: Any?): ApServiceInjector =
        ApServiceInjector(FakeBackend(binder), log = {}, addressResolver = { fakeAddr })

    // ---- 降级路径：任何一步失败都不能留下半套注入状态 ----

    @Test
    fun `null binder degrades`() {
        val r = injector(null).inject(cfg)
        assertTrue(r is Degraded && r.reason.contains("binder"))
    }

    @Test
    fun `detached stub degrades on outer lookup`() {
        val r = injector(DetachedStub()).inject(cfg)
        assertTrue(r is Degraded && r.reason.contains("外层"))
    }

    @Test
    fun `missing field degrades with field name`() {
        val r = injector(FakeWifiApStub(BrokenWifiApService())).inject(cfg)
        assertTrue(r is Degraded && r.reason.contains("mIsSystemApEnabled"))
    }

    @Test
    fun `missing notify method degrades`() {
        val r = injector(FakeWifiApStub(NoNotifyWifiApService())).inject(cfg)
        assertTrue(r is Degraded && r.reason.contains("notifyOnApCreated"))
    }

    @Test
    fun `missing tether interface still injects core fields`() {
        // G8b 语义：地址不再绑架核心字段 —— notifier 挂不上会让整条补偿路径失效（G7 实证）。
        // 地址缺失时核心字段照注、返回 Injected，地址由 TETHER 广播 / 补偿窗 / 通知运行时补齐。
        val service = FakeWifiApService()
        val inj = ApServiceInjector(FakeBackend(FakeWifiApStub(service)), log = {}) { null }
        assertEquals(Injected, inj.inject(cfg))
        assertEquals("MiCar-Hotspot", service.mSsid)
        assertTrue(service.mIsSystemApEnabled)
        assertEquals(null, service.mIpAddress)   // 地址确实没填
        // notifier 运行时也拿不到地址 → 照常通知（ip/mac 传 null 由手机端容忍/重连兜底）
        service.mApInfoNotifier.run()
        assertEquals(1, service.notifyCount)
    }

    // ---- 注入语义 ----

    @Test
    fun `inject sets all fields and notifier delivers them`() {
        val service = FakeWifiApService()
        assertEquals(Injected, injector(FakeWifiApStub(service)).inject(cfg))

        assertEquals("MiCar-Hotspot", service.mSsid)
        assertEquals("12345678", service.mPassphrase)
        assertEquals(36, service.mChannel)
        assertEquals("192.168.43.1", service.mIpAddress)
        assertEquals("aa:bb:cc:dd:ee:ff", service.mMac)
        // 风险 R-03：置位后 SDK 的 stopTethering 会早退，用户热点不被关
        assertTrue(service.mIsSystemApEnabled)

        // 复用分支命中时 SDK 会 run 这个 notifier；它按字段现值通知（与 SDK 自己的 lambda 一致）
        service.mApInfoNotifier.run()
        assertEquals(1, service.notifyCount)
        assertEquals("MiCar-Hotspot", service.lastSsid)
        assertEquals("12345678", service.lastPassword)
        assertEquals("192.168.43.1", service.lastIp)
        assertEquals("aa:bb:cc:dd:ee:ff", service.lastMac)
        assertEquals(5180, service.lastFrequency)  // ch36 → 5180MHz
    }

    @Test
    fun `notifier reads live fields not stale captures`() {
        val service = FakeWifiApService()
        injector(FakeWifiApStub(service)).inject(cfg)

        // 模拟 SDK 侧在通知前改了字段（或我们第二次注入改了值）
        service.mSsid = "New-SSID"
        service.mChannel = 149
        service.mApInfoNotifier.run()
        assertEquals("New-SSID", service.lastSsid)
        assertEquals(5745, service.lastFrequency)  // ch149 → 5745MHz
    }

    @Test
    fun `repeated inject is idempotent and replaces notifier`() {
        val service = FakeWifiApService()
        val inj = injector(FakeWifiApStub(service))
        assertEquals(Injected, inj.inject(cfg))
        val firstNotifier = service.mApInfoNotifier
        assertEquals(Injected, inj.inject(cfg))

        assertTrue(service.mApInfoNotifier !== firstNotifier)
        service.mApInfoNotifier.run()
        assertEquals(1, service.notifyCount)  // 旧 notifier 不再可达，只通知一次
    }

    // ---- findOuterService 的两条匹配路径 ----

    @Test
    fun `outer found via this$0 synthetic field`() {
        val service = FakeWifiApService()
        assertEquals(service, injector(FakeWifiApStub(service)).findOuterService(FakeWifiApStub(service)))
    }
    // 「binder 本身就是 Service 实例 → 原样返回」的早退分支需要与 SDK 同名的类才能触发，
    // 测试源码里建同名类会与编译桩冲突，该分支留给真机 V7（升版自检）验证。

    // ---- G8：findOuterService 泛化到 ShareLinkService ----

    @Test
    fun `sharelink stub outer found via this$0 with explicit class`() {
        val outer = Object()
        assertEquals(
            outer,
            injector(null).findOuterService(FakeShareLinkStub(outer), ApReuseRefs.SHARELINK_CLASS),
        )
    }

    @Test
    fun `sharelink stub outer resolved via field-name regardless of class`() {
        // this$0 字段名匹配是类无关的（WifiApStub 与 ShareLinkStub 都靠它），这是设计而非漏洞：
        // 反射注入本来就发生在「我们主动 bind 的那个服务」的 binder 上，不存在认错对象的问题。
        val outer = Object()
        assertEquals(outer, injector(null).findOuterService(FakeShareLinkStub(outer)))
    }

    // ---- 纯函数：信道→频率 & 网口名 ----

    @Test
    fun `frequency to channel mapping mirrors sdk table`() {
        assertEquals(1, ApServiceInjector.channelFromFrequency(2412))
        assertEquals(36, ApServiceInjector.channelFromFrequency(5180))
        assertEquals(48, ApServiceInjector.channelFromFrequency(5240))
        assertEquals(149, ApServiceInjector.channelFromFrequency(5745))
        assertEquals(157, ApServiceInjector.channelFromFrequency(5785))
        assertEquals(165, ApServiceInjector.channelFromFrequency(5825))
        // 表率外（含 STA 未连接的 -1）一律 0，调用方回退默认信道
        assertEquals(0, ApServiceInjector.channelFromFrequency(2437))
        assertEquals(0, ApServiceInjector.channelFromFrequency(-1))
    }

    @Test
    fun `channel to frequency mapping`() {
        assertEquals(2412, ApServiceInjector.frequencyForChannel(1))
        assertEquals(2437, ApServiceInjector.frequencyForChannel(6))
        assertEquals(2462, ApServiceInjector.frequencyForChannel(11))
        assertEquals(2484, ApServiceInjector.frequencyForChannel(14))
        assertEquals(5180, ApServiceInjector.frequencyForChannel(36))
        assertEquals(5200, ApServiceInjector.frequencyForChannel(40))
        assertEquals(5500, ApServiceInjector.frequencyForChannel(100))
        assertEquals(5745, ApServiceInjector.frequencyForChannel(149))
        assertEquals(5825, ApServiceInjector.frequencyForChannel(165))
        assertEquals(0, ApServiceInjector.frequencyForChannel(0))
    }

    @Test
    fun `tether interface name whitelist`() {
        assertTrue(ApServiceInjector.looksLikeTetherIf("ap0"))
        assertTrue(ApServiceInjector.looksLikeTetherIf("wlan1"))
        assertTrue(ApServiceInjector.looksLikeTetherIf("swlan0"))
        assertTrue(ApServiceInjector.looksLikeTetherIf("softap0"))
        assertTrue(ApServiceInjector.looksLikeTetherIf("ap1"))
        // 单 radio 车机关 Wi-Fi 后 AP 可复用 wlan0（注入器仅在 transport=ap 即 STA 关闭时运行）
        assertTrue(ApServiceInjector.looksLikeTetherIf("wlan0"))
        assertTrue(!ApServiceInjector.looksLikeTetherIf("p2p-wlan0-0"))
        assertTrue(!ApServiceInjector.looksLikeTetherIf("eth0"))
    }

    @Test
    fun `selfcheck passes on well-formed service and fails on broken`() {
        val inj = injector(FakeWifiApStub(FakeWifiApService()))
        assertNull(inj.selfCheck(FakeWifiApService()))
        assertTrue(inj.selfCheck(BrokenWifiApService())!!.contains("mIsSystemApEnabled"))
        assertTrue(inj.selfCheck(NoNotifyWifiApService())!!.contains("notifyOnApCreated"))
    }
}
