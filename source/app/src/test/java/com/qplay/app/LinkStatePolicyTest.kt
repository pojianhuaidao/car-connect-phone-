package com.qplay.app

import com.qplay.app.LinkStatePolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the two behaviours the user asked for, which look identical at the SDK level but must
 * diverge in what the car does next:
 *
 *  - a disconnect the user asked for (car button, or the phone's own "disconnect") must stay down;
 *  - a disconnect nobody asked for (link jitter, Wi-Fi group loss, heartbeat timeout) must come back
 *    by itself.
 *
 * Both used to take the same branch — "re-advertise" — which is why pressing Disconnect on the car
 * was followed by the phone reconnecting seconds later.
 */
class LinkStatePolicyTest {

    @Test
    fun `manual stop on the car never auto-reconnects`() {
        // paused=true is set by IccoaManager before the SDK's disconnect callback arrives, so the
        // reason code on that callback is irrelevant.
        assertEquals(Action.STAY_STOPPED, LinkStatePolicy.onDisconnected(-1, true))
        assertEquals(Action.STAY_STOPPED, LinkStatePolicy.onDisconnected(11, true))
    }

    @Test
    fun `disconnect by the phone user stays down`() {
        assertEquals(Action.STAY_STOPPED, LinkStatePolicy.onDisconnected(11, false))
    }

    @Test
    fun `unexpected disconnect reconnects`() {
        assertEquals(Action.AUTO_RECONNECT, LinkStatePolicy.onDisconnected(-1, false))
        assertEquals("unknown reason codes are abnormal by definition", Action.AUTO_RECONNECT, LinkStatePolicy.onDisconnected(0, false))
    }

    // ---- shouldDeferCastStop: state=5 carries param=-1 and must not pre-empt the real reason ----

    @Test
    fun `cast stop(5) defers the reconnect decision to the paired DISCONNECTED(1)`() {
        // The SDK always fires onWfdSinkStopped() as notify(id, 5, -1); the genuine reason
        // (user/phone-initiated = param 11) rides the state=1 callback that follows milliseconds later.
        // Deciding "abnormal → re-advertise now" on state=5 is what made the phone reconnect seconds
        // after the user hit Disconnect, and produced a spurious re-advertise against a still-tearing-
        // down P2P group (→ 10003/10008 hammering).
        assertEquals(true, LinkStatePolicy.shouldDeferCastStop(5, -1, false))
    }

    @Test
    fun `state=1 is authoritative and never deferred`() {
        assertEquals(false, LinkStatePolicy.shouldDeferCastStop(1, 11, false))
        assertEquals(false, LinkStatePolicy.shouldDeferCastStop(1, -1, false))
    }

    @Test
    fun `already paused means nothing to defer`() {
        // Manual stop already set paused=true and tore the link down; a late state=5 must not arm
        // a safety-net timer.
        assertEquals(false, LinkStatePolicy.shouldDeferCastStop(5, -1, true))
    }
}
