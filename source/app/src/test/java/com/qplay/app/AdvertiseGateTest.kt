package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AdvertiseGate] 分支口径：模式判断、热点三态、用户跳过出口。
 *
 * 每一条都对应一个真实现场 —— 热点没开就广播会让手机在入网阶段静默失败（10003/10008），
 * 而隐藏热点状态的 ROM 又不能因此永远不广播，两头都由这里钉住。
 */
class AdvertiseGateTest {

    @Test
    fun `ap transport maps to car hotspot mode`() {
        assertEquals(LinkMode.CAR_HOTSPOT, AdvertiseGate.modeOf(true))
    }

    @Test
    fun `p2p transport maps to wifi direct mode`() {
        assertEquals(LinkMode.WIFI_DIRECT, AdvertiseGate.modeOf(false))
    }

    @Test
    fun `wifi direct advertises without ever reading the hotspot`() {
        assertEquals(
            AdvertiseAction.ALLOW,
            AdvertiseGate.decide(LinkMode.WIFI_DIRECT, HotspotState.DISABLED, bypassed = false)
        )
        assertEquals(
            AdvertiseAction.ALLOW,
            AdvertiseGate.decide(LinkMode.WIFI_DIRECT, HotspotState.UNKNOWN, bypassed = false)
        )
    }

    @Test
    fun `car hotspot enabled allows advertising`() {
        assertEquals(
            AdvertiseAction.ALLOW,
            AdvertiseGate.decide(LinkMode.CAR_HOTSPOT, HotspotState.ENABLED, bypassed = false)
        )
    }

    @Test
    fun `car hotspot disabled blocks advertising and asks the user to turn it on`() {
        assertEquals(
            AdvertiseAction.PROMPT_HOTSPOT,
            AdvertiseGate.decide(LinkMode.CAR_HOTSPOT, HotspotState.DISABLED, bypassed = false)
        )
    }

    @Test
    fun `unreadable hotspot state prompts but is not a hard failure - user can continue`() {
        assertEquals(
            AdvertiseAction.PROMPT_HOTSPOT,
            AdvertiseGate.decide(LinkMode.CAR_HOTSPOT, HotspotState.UNKNOWN, bypassed = false)
        )
        assertEquals(
            AdvertiseAction.ALLOW,
            AdvertiseGate.decide(LinkMode.CAR_HOTSPOT, HotspotState.UNKNOWN, bypassed = true)
        )
    }

    @Test
    fun `bypass wins over a disabled hotspot - a manual decision is never re-litigated`() {
        assertEquals(
            AdvertiseAction.ALLOW,
            AdvertiseGate.decide(LinkMode.CAR_HOTSPOT, HotspotState.DISABLED, bypassed = true)
        )
    }

    @Test
    fun `hotspot turned off mid-run blocks the next advertise attempt`() {
        // 同一个车载热点模式，先后两次广播：先开后关 —— 第二次必须被拦。
        assertEquals(
            AdvertiseAction.ALLOW,
            AdvertiseGate.decide(LinkMode.CAR_HOTSPOT, HotspotState.ENABLED, bypassed = false)
        )
        assertEquals(
            AdvertiseAction.PROMPT_HOTSPOT,
            AdvertiseGate.decide(LinkMode.CAR_HOTSPOT, HotspotState.DISABLED, bypassed = false)
        )
    }

    @Test
    fun `unknown state is reported as uncertain so the wording can differ`() {
        assertTrue(AdvertiseGate.isUncertain(HotspotState.UNKNOWN))
        assertFalse(AdvertiseGate.isUncertain(HotspotState.DISABLED))
        assertFalse(AdvertiseGate.isUncertain(HotspotState.ENABLED))
    }
}
