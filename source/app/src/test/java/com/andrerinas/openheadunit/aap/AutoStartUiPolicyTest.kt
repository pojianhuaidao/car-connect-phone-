package com.andrerinas.openheadunit.aap

import com.andrerinas.openheadunit.aap.AutoStartUiPolicy.Suppression
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression gate for the "MiAuto walks in front of everything on its own" report.
 *
 * DiAuto-report-20261021-130605 contains twenty-five `MATCH! Starting AapService via Bluetooth
 * Auto-start` lines, all for the same already-paired phone. Seven are followed 17–60 ms later by an
 * `ICCOA projection: onPause` that nothing else explains — no back press, no `state=6`, no
 * `SystemHome`; those seven are the "mirror suddenly isn't there any more" half of the complaint. The
 * other eighteen land while the mirror is already backgrounded, which is the "it just sits on the
 * MiAuto home screen" half. The densest minute carries eight events inside 56.8 s, the closest two
 * 620 ms apart. The cases below replay that measured arrival pattern, so the gate cannot be
 * re-broken quietly.
 */
class AutoStartUiPolicyTest {

    /** The densest observed run, as offsets from its first event, in ms. */
    private val burst = listOf(0L, 19_596L, 25_416L, 26_036L, 27_333L, 29_842L, 35_792L, 56_790L)

    /** Feeds real arrival offsets through the policy, keeping the stamp the caller would keep. */
    private fun launchedOffsets(events: List<Long>, projectionOnScreen: Boolean): List<Long> {
        var lastLaunchAt: Long? = null
        return events.filter { offset ->
            val decision = AutoStartUiPolicy.decide(
                projectionOnScreen = projectionOnScreen,
                now = BASE + offset,
                lastLaunchAt = lastLaunchAt,
            )
            if (decision.launch) lastLaunchAt = decision.launchedAt
            decision.launch
        }
    }

    @Test
    fun `first connect of the drive still opens the app`() {
        val r = AutoStartUiPolicy.decide(projectionOnScreen = false, now = 100_000L, lastLaunchAt = null)
        assertTrue(r.launch)
        assertEquals(100_000L, r.launchedAt)
        assertNull(r.suppressed)
    }

    @Test
    fun `a live projection never gets to raise another screen`() {
        // The reported bug itself: an ACL reconnect while the mirror is on screen.
        val r = AutoStartUiPolicy.decide(projectionOnScreen = true, now = 100_000L, lastLaunchAt = null)
        assertEquals(false, r.launch)
        assertEquals(Suppression.PROJECTION_ON_SCREEN, r.suppressed)
        assertNull(r.launchedAt)
    }

    @Test
    fun `the whole live-projection burst is swallowed`() {
        assertEquals(0, launchedOffsets(burst, projectionOnScreen = true).size)
    }

    @Test
    fun `the same burst with nothing on screen raises the screen once, not eight times`() {
        assertEquals(listOf(0L), launchedOffsets(burst, projectionOnScreen = false))
    }

    @Test
    fun `suppressed events do not extend the window`() {
        // The window must run from the last time a screen actually came up. Measured against the
        // last *event* instead, a link that flaps forever would never auto-open again.
        val cooldown = AutoStartUiPolicy.UI_LAUNCH_COOLDOWN_MS
        assertEquals(listOf(0L, cooldown), launchedOffsets(listOf(0L, cooldown - 1, cooldown), projectionOnScreen = false))
    }

    @Test
    fun `window boundary is exclusive at the far end`() {
        val cooldown = AutoStartUiPolicy.UI_LAUNCH_COOLDOWN_MS

        assertEquals(
            Suppression.COOLDOWN,
            AutoStartUiPolicy.decide(projectionOnScreen = false, now = BASE + cooldown - 1, lastLaunchAt = BASE).suppressed
        )
        assertTrue(
            AutoStartUiPolicy.decide(projectionOnScreen = false, now = BASE + cooldown, lastLaunchAt = BASE).launch
        )
    }

    @Test
    fun `a launch stamp in the future never suppresses`() {
        // elapsedRealtime does not go backwards, but a negative delta must never read as "recent".
        val r = AutoStartUiPolicy.decide(projectionOnScreen = false, now = BASE, lastLaunchAt = BASE + 10_000)
        assertTrue(r.launch)
    }

    // ---- the stateful path both receivers actually call ------------------------------------

    @Before
    fun clearSharedStamp() {
        // The stamp is process-wide on purpose (a fresh receiver instance per broadcast), so tests
        // must not inherit each other's order.
        AutoStartUiPolicy.resetForTests()
    }

    @Test
    fun `evaluate consumes the window only when it grants a launch`() {
        assertTrue(AutoStartUiPolicy.evaluate(projectionOnScreen = false, now = BASE).launch)
        assertEquals(
            Suppression.COOLDOWN,
            AutoStartUiPolicy.evaluate(projectionOnScreen = false, now = BASE + 1_000).suppressed
        )
    }

    @Test
    fun `a suppressed event does not push the window out`() {
        assertTrue(AutoStartUiPolicy.evaluate(projectionOnScreen = false, now = BASE).launch)
        AutoStartUiPolicy.evaluate(projectionOnScreen = false, now = BASE + 30_000)
        val cooldown = AutoStartUiPolicy.UI_LAUNCH_COOLDOWN_MS
        assertTrue(AutoStartUiPolicy.evaluate(projectionOnScreen = false, now = BASE + cooldown).launch)
    }

    @Test
    fun `the two auto-start sources share one window`() {
        // Bluetooth fires first; the Wi-Fi check that AapService re-runs off the back of that service
        // start must not get a second screen past the driver inside the same window. Two independent
        // stamps would allow exactly that.
        assertTrue(AutoStartUiPolicy.evaluate(projectionOnScreen = false, now = BASE).launch)
        assertEquals(
            Suppression.COOLDOWN,
            AutoStartUiPolicy.evaluate(projectionOnScreen = false, now = BASE + 500).suppressed
        )
    }

    @Test
    fun `a projection on screen never burns the window`() {
        // Suppressing because a projection is up must not also spend the cooldown, or auto-start would
        // be dead for a minute after every session nobody asked to be interrupted.
        assertFalse(AutoStartUiPolicy.evaluate(projectionOnScreen = true, now = BASE).launch)
        assertTrue(AutoStartUiPolicy.evaluate(projectionOnScreen = false, now = BASE + 1_000).launch)
    }

    private companion object {
        const val BASE = 1_792_558_842_185L
    }
}
