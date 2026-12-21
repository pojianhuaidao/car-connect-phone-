package com.andrerinas.openheadunit.connection

import com.andrerinas.openheadunit.connection.PhoneGoHomePolicy.Event
import com.andrerinas.openheadunit.connection.PhoneGoHomePolicy.Ignore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression gate for the "mirror bounces me out on its own" loop.
 *
 * DiAuto-report-20261021-130605 holds 24 `PHONE_GO_HOME(6)` reports, of which the car obeyed 18 (the
 * other six arrived while the mirror was already backgrounded) — 0.1.9 had no rule here at all — and
 * **zero** `state=7` reports saying the phone came back. Two shapes are replayed below, both counted
 * from the log rather than assumed:
 *
 *  - An echo of our own rebind: seven of the twenty-four land 965–2125 ms after a `cast started`,
 *    five of them inside one twelve-second stretch (1792339294 → 1792339304). The driver taps the
 *    icon, the mirror rebinds, the phone echoes, the car leaves again — no way out.
 *  - A re-announcement: six reports inside ten seconds at 1792204328962 → 1792204338939, while the
 *    mirrored phone was demonstrably still being driven (its UIBC back-channel had just come up and
 *    the SDK had rendered a frame).
 */
class PhoneGoHomePolicyTest {

    /** A `Result` for a report the car should act on. */
    private fun actedOn(r: PhoneGoHomePolicy.Result) {
        assertTrue("expected the car to follow the phone home, got ${r.ignored}: ${r.detail}", r.goHome)
        assertNull(r.detail)
    }

    @Test
    fun `a genuine home press with nothing recent going on is honoured`() {
        actedOn(PhoneGoHomePolicy.decide(Event.GO_TO_DESKTOP, now = 10_000, lastGoHomeAt = null, lastCastStartedAt = null))
    }

    @Test
    fun `the seven measured echo reports are all ignored`() {
        // Gap from `cast started` to the next state 6, in ms, counted straight out of the log.
        val echoes = listOf(1_508L, 1_168L, 1_002L, 965L, 1_096L, 2_125L, 1_861L)

        for (gap in echoes) {
            val castStartedAt = 1_000_000L
            val r = PhoneGoHomePolicy.decide(
                Event.GO_TO_DESKTOP,
                now = castStartedAt + gap,
                lastGoHomeAt = null,
                lastCastStartedAt = castStartedAt,
            )
            assertEquals("echo ${gap}ms after rebinding must not bounce the car home", Ignore.CAST_ECHO, r.ignored)
            assertTrue(r.detail!!.contains("回声"))
        }
    }

    @Test
    fun `one honoured report is not followed by five more car-home trips`() {
        // The 1792204328962 burst: six reports at these offsets from the last `cast started`, which
        // was already 13 s earlier and so outside the echo window.
        val castStartedAt = 1_792_204_315_954L
        val reportAt = listOf(13_008L, 15_782L, 17_063L, 18_149L, 19_324L, 22_985L)

        var lastGoHomeAt: Long? = null
        var honoured = 0
        for (offset in reportAt) {
            val now = castStartedAt + offset
            val r = PhoneGoHomePolicy.decide(Event.GO_TO_DESKTOP, now, lastGoHomeAt, castStartedAt)
            if (r.goHome) {
                honoured++
                lastGoHomeAt = now
            } else {
                assertEquals(Ignore.RATE_LIMITED, r.ignored)
            }
        }
        assertEquals("six re-announcements of one home press must move the car UI once", 1, honoured)
    }

    @Test
    fun `the phone returning to the mirror ends the follow-home state`() {
        // After a 7 the next 6 is a fresh press, not a re-announcement, even though the earlier one
        // is still inside the minimum interval.
        val first = PhoneGoHomePolicy.decide(Event.GO_TO_DESKTOP, 100_000, null, 0L)
        actedOn(first)

        val back = PhoneGoHomePolicy.decide(Event.BACK_TO_FOREGROUND, 101_000, 100_000, 90_000)
        assertEquals(false, back.goHome)
        assertEquals(Ignore.BACK_TO_FOREGROUND, back.ignored)

        actedOn(PhoneGoHomePolicy.decide(Event.GO_TO_DESKTOP, 102_000, lastGoHomeAt = null, lastCastStartedAt = 90_000))
    }

    @Test
    fun `a home press well after the mirror settled is still honoured`() {
        // The settle window must not swallow a deliberate press a minute into the session.
        actedOn(
            PhoneGoHomePolicy.decide(
                Event.GO_TO_DESKTOP,
                now = 1_000_000L + 60_000L,
                lastGoHomeAt = null,
                lastCastStartedAt = 1_000_000L,
            )
        )
    }

    @Test
    fun `a report older than the minimum interval is a new press, not a repeat`() {
        actedOn(
            PhoneGoHomePolicy.decide(
                Event.GO_TO_DESKTOP,
                now = 100_000L + PhoneGoHomePolicy.GO_HOME_MIN_INTERVAL_MS,
                lastGoHomeAt = 100_000L,
                lastCastStartedAt = null,
            )
        )
    }

    @Test
    fun `the driver gets a moment to come back before the next report counts again`() {
        // One millisecond short of the interval is still the same announcement: this is precisely
        // the window in which the driver is tapping the icon to get back into the mirror.
        val r = PhoneGoHomePolicy.decide(
            Event.GO_TO_DESKTOP,
            now = 100_000L + PhoneGoHomePolicy.GO_HOME_MIN_INTERVAL_MS - 1,
            lastGoHomeAt = 100_000L,
            lastCastStartedAt = null,
        )
        assertEquals(Ignore.RATE_LIMITED, r.ignored)
    }

    @Test
    fun `a report before the cast timestamp is not treated as an echo`() {
        // Guards against unsigned/negative deltas misfiring the window (e.g. a clock that went
        // backwards, or a session that had not reported cast start yet).
        actedOn(PhoneGoHomePolicy.decide(Event.GO_TO_DESKTOP, now = 100_000L, lastGoHomeAt = null, lastCastStartedAt = 200_000L))
    }
}
