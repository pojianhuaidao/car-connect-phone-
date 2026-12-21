package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ApReuseGuard] 纯判定（G4）：注入/补偿的门卫口径。
 */
class ApReuseGuardTest {

    @Test
    fun `armed requires flag and ap transport`() {
        assertFalse(ApReuseGuard.isArmed(false, "ap"))
        assertFalse(ApReuseGuard.isArmed(true, "p2p"))
        assertFalse(ApReuseGuard.isArmed(true, "both"))
        assertTrue(ApReuseGuard.isArmed(true, "ap"))
    }

    @Test
    fun `notify only when not already created and notifier present`() {
        assertFalse(ApReuseGuard.shouldNotify(apCreated = true, notifierPresent = true))
        assertTrue(ApReuseGuard.shouldNotify(apCreated = false, notifierPresent = true))
        // apCreated 读不到（字段漂移）时按「未通知」处理，靠代次+幂等兜底
        assertTrue(ApReuseGuard.shouldNotify(apCreated = null, notifierPresent = true))
        assertFalse(ApReuseGuard.shouldNotify(apCreated = false, notifierPresent = false))
    }

    @Test
    fun `session up never compensates once ap created`() {
        assertFalse(ApReuseGuard.compensateOnSessionUp(true))
        assertTrue(ApReuseGuard.compensateOnSessionUp(false))
        assertTrue(ApReuseGuard.compensateOnSessionUp(null))
    }

    @Test
    fun `patch accept watchdog only when not connected and client live`() {
        // 存量客户端实测可达 + SDK 尚未判定接入 → 补
        assertTrue(ApReuseGuard.shouldPatchAcceptWatchdog(apConnected = false, clientLive = true))
        // 字段读不到（漂移）按「未接入」处理，幂等由反射写入前的复查兜底
        assertTrue(ApReuseGuard.shouldPatchAcceptWatchdog(apConnected = null, clientLive = true))
        // SDK 自己的回调已经赢了 → 不补
        assertFalse(ApReuseGuard.shouldPatchAcceptWatchdog(apConnected = true, clientLive = true))
        // 没有存活客户端（ARP 残留 ping 不通 / 无客户端）→ 永远不补
        assertFalse(ApReuseGuard.shouldPatchAcceptWatchdog(apConnected = false, clientLive = false))
        assertFalse(ApReuseGuard.shouldPatchAcceptWatchdog(apConnected = true, clientLive = false))
    }

    @Test
    fun `state mapping is total`() {
        assertEquals(ApReusePolicy.ApState.ENABLED, ApReuseGuard.mapState(HotspotState.ENABLED))
        assertEquals(ApReusePolicy.ApState.DISABLED, ApReuseGuard.mapState(HotspotState.DISABLED))
        assertEquals(ApReusePolicy.ApState.UNKNOWN, ApReuseGuard.mapState(HotspotState.UNKNOWN))
    }

    @Test
    fun `default channel is 36 - 5G band requirement`() {
        assertEquals(36, ApReuseGuard.DEFAULT_CHANNEL)
    }
}
