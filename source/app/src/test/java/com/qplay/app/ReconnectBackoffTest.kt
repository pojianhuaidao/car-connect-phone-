package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the reconnect-backoff ladder the on-car log demanded.
 *
 * A single abnormal drop used to trigger a fixed 1.2 s re-advertise while the phone's Wi-Fi P2P
 * group was still tearing down, so the car hammered it and kept getting 10003 / 10006 / 10008 —
 * recovery took ~80 s. These tests lock the exponential ladder (base → ×2 → …, capped), the
 * "only wireless-bring-up failures back off" rule, and the reset, so the timing can never silently
 * drift back to the fixed-interval behaviour.
 */
class ReconnectBackoffTest {

    @Test
    fun `first wireless bring-up failure keeps the familiar base interval`() {
        assertEquals(ReconnectBackoff.BASE_MS, ReconnectBackoff.nextDelayMs(true, 1))
    }

    @Test
    fun `consecutive wireless failures double then cap`() {
        assertEquals(ReconnectBackoff.BASE_MS, ReconnectBackoff.nextDelayMs(true, 1))
        assertEquals(2_400L, ReconnectBackoff.nextDelayMs(true, 2))
        assertEquals(4_800L, ReconnectBackoff.nextDelayMs(true, 3))
        assertEquals(ReconnectBackoff.MAX_MS, ReconnectBackoff.nextDelayMs(true, 4))
        // Never exceeds the cap, no matter how long the streak.
        assertEquals(ReconnectBackoff.MAX_MS, ReconnectBackoff.nextDelayMs(true, 5))
        assertEquals(ReconnectBackoff.MAX_MS, ReconnectBackoff.nextDelayMs(true, 99))
    }

    @Test
    fun `non-wireless failures never back off`() {
        // e.g. 10002 (bad parameter) or 10005 (startCast failed) are unrelated to radio teardown.
        assertEquals(ReconnectBackoff.BASE_MS, ReconnectBackoff.nextDelayMs(false, 7))
        assertEquals(0, ReconnectBackoff.streakAfterFailure(3, 10005)) // and they reset the streak
    }

    @Test
    fun `streak only grows for the wireless family`() {
        assertEquals(1, ReconnectBackoff.streakAfterFailure(0, 10003))
        assertEquals(2, ReconnectBackoff.streakAfterFailure(1, 10006))
        assertEquals(3, ReconnectBackoff.streakAfterFailure(2, 10008))
        // A non-wireless failure in the middle wipes it — we do not punish the radio for app bugs.
        assertEquals(0, ReconnectBackoff.streakAfterFailure(3, 10001))
    }

    @Test
    fun `wireless family membership covers the observed codes`() {
        assertEquals(true, ReconnectBackoff.isWirelessBringupFailure(10003))
        assertEquals(true, ReconnectBackoff.isWirelessBringupFailure(10006))
        assertEquals(true, ReconnectBackoff.isWirelessBringupFailure(10008))
        assertEquals(false, ReconnectBackoff.isWirelessBringupFailure(10001))
        assertEquals(false, ReconnectBackoff.isWirelessBringupFailure(10002))
        assertEquals(false, ReconnectBackoff.isWirelessBringupFailure(10004))
        assertEquals(false, ReconnectBackoff.isWirelessBringupFailure(10005))
        assertEquals(false, ReconnectBackoff.isWirelessBringupFailure(10007))
    }

    @Test
    fun `streak resets to zero when the link comes alive`() {
        assertEquals(0, ReconnectBackoff.resetStreak())
    }
}
