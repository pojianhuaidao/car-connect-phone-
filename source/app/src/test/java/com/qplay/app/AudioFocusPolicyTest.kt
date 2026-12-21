package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins when the app is allowed to re-arm the SDK's audio focus.
 *
 * The SDK keeps a one-shot latch (`mEnabledAudioFocusGain`) around `requestAudioFocus()`: once it
 * has been spent, a permanent focus loss (-1) or a rejected request (-4) is never retried, and every
 * audio frame is dropped with `no focus, drop data`. On the head unit that reads as "connected, the
 * phone says it is playing, the car is silent".
 *
 * `allowGainAudioFocus()` re-opens that latch — but calling it a little too eagerly steals focus
 * from the car's own radio or navigation prompt, so the limits below matter as much as the trigger.
 */
class AudioFocusPolicyTest {

    @Test
    fun `permanent loss while the phone is playing asks for a re-arm`() {
        assertTrue(AudioFocusPolicy.shouldRearm(true, true, -1, 10_000, 0, 10_000))
    }

    @Test
    fun `a rejected request is the same dead end and also re-arms`() {
        assertTrue(AudioFocusPolicy.shouldRearm(true, true, -4, 10_000, 0, 10_000))
    }

    @Test
    fun `transient losses are left to the system`() {
        // -2 / -3 come with a matching gain callback later; the SDK resumes on its own then.
        assertFalse(AudioFocusPolicy.isNotHolding(-2))
        assertFalse(AudioFocusPolicy.isNotHolding(-3))
        assertFalse(AudioFocusPolicy.shouldRearm(true, true, -2, 10_000, 0, 10_000))
        // 0 = the request is still in flight.
        assertFalse(AudioFocusPolicy.shouldRearm(true, true, 0, 10_000, 0, 10_000))
    }

    @Test
    fun `a stream that never got a focus event at all also re-arms`() {
        // The 0.1.8.3 field trace: a notification played first and held the shared focus state
        // (music and notification use the same default attributes -> same key). When it stopped,
        // the state was removed and music fell into "fresh state, no focus, latch already spent".
        // Music itself never received a single focus callback, which is why NO_EVENT must count.
        assertTrue(AudioFocusPolicy.isNotHolding(AudioFocusPolicy.NO_EVENT))
        assertTrue(AudioFocusPolicy.shouldRearm(true, true, AudioFocusPolicy.NO_EVENT, 10_000, 0, 10_000))
        // -5 = the SDK abandoned focus for that stream by itself (stopPlayer).
        assertTrue(AudioFocusPolicy.isNotHolding(-5))
        assertTrue(AudioFocusPolicy.shouldRearm(true, true, -5, 10_000, 0, 10_000))
    }

    @Test
    fun `holding focus needs no action`() {
        assertFalse(AudioFocusPolicy.shouldRearm(true, true, 1, 10_000, 0, 10_000))
    }

    @Test
    fun `nothing is done when the phone is not playing`() {
        // Grabbing focus here would evict the car radio for no audible benefit.
        assertFalse(AudioFocusPolicy.shouldRearm(true, false, -1, 10_000, 0, 10_000))
    }

    @Test
    fun `nothing is done without a session`() {
        assertFalse(AudioFocusPolicy.shouldRearm(false, true, -1, 10_000, 0, 10_000))
    }

    @Test
    fun `re-arms are throttled and eventually given up`() {
        // Too soon after the loss: give the system a moment to hand focus back by itself.
        assertFalse(AudioFocusPolicy.shouldRearm(true, true, -1, 500, 0, 60_000))
        // Too soon after the previous attempt (would otherwise hammer requestAudioFocus).
        assertFalse(AudioFocusPolicy.shouldRearm(true, true, -1, 60_000, 1, 1_000))
        // Budget exhausted: whoever holds focus is not letting go; stop fighting it.
        assertFalse(
            AudioFocusPolicy.shouldRearm(
                true, true, -1, 60_000, AudioFocusPolicy.MAX_STRIKES, 60_000
            )
        )
    }

    @Test
    fun `only a real gain resets the strike budget`() {
        assertEquals(0, AudioFocusPolicy.strikesAfterFocusEvent(3, 1))
        // A repeated -4 must NOT reset the budget, or a denied request would loop forever.
        assertEquals(3, AudioFocusPolicy.strikesAfterFocusEvent(3, -4))
        assertEquals(3, AudioFocusPolicy.strikesAfterFocusEvent(3, -1))
        assertEquals(3, AudioFocusPolicy.strikesAfterFocusEvent(3, 0))
    }

    @Test
    fun `a focus we abandoned ourselves is re-armed sooner than a focus we were stripped of`() {
        // -5 is reported only by stopPlayer()/abandonAudioFocus(), i.e. WE handed focus back, so there
        // is nobody to wait out; -1/-4 mean somebody else holds it (or the policy refused us) and a
        // grab that soon would evict the car's radio/navigation and start a fresh GAIN-LOSS round.
        //
        // This is the measured majority of the dropout: 3 of the 5 music-focus gaps in
        // DiAuto-report-20261021-083257 (28.6s of 42.4s) started with -5, at 6.3s / 9.9s / 12.5s each.
        assertTrue(AudioFocusPolicy.shouldRearm(true, true, -5, 2_000, 0, 60_000))
        assertFalse(AudioFocusPolicy.shouldRearm(true, true, -1, 2_000, 0, 60_000))
        assertFalse(AudioFocusPolicy.shouldRearm(true, true, -4, 2_000, 0, 60_000))
    }

    @Test
    fun `the faster grace still leaves a beat for the SDK to re-arm its own latch`() {
        // createPlayer() opens the latch by itself when focusGain == 1, so an abandon followed by a
        // player rebuild needs no help from us. Do not spend a strike inside that window.
        assertFalse(AudioFocusPolicy.shouldRearm(true, true, -5, 500, 0, 60_000))
        assertTrue(AudioFocusPolicy.shouldRearm(true, true, -5, AudioFocusPolicy.REARM_AFTER_ABANDON_MS, 0, 60_000))
    }

    @Test
    fun `the fast path does not bypass the throttle or the budget`() {
        // Spacing between re-arms and the give-up cap exist to stop us hammering requestAudioFocus;
        // shortening only the initial grace must not quietly remove either.
        assertFalse(AudioFocusPolicy.shouldRearm(true, true, -5, 60_000, 1, 1_000))
        assertFalse(
            AudioFocusPolicy.shouldRearm(
                true, true, -5, 60_000, AudioFocusPolicy.MAX_STRIKES, 60_000
            )
        )
    }
}
