package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the key translation that makes the steering wheel work at all.
 *
 * The bug being guarded: every wheel press used to be dropped inside `CommManager.sendKey()`, and
 * once that gate is opened the *values* matter — a PLAY_PAUSE that always sends PAUSE looks like
 * "the button does nothing" for anyone whose music is already paused.
 */
class MediaKeyMapTest {

    private val keyMediaNext = 87
    private val keyMediaPrevious = 88
    private val keyMediaPlay = 126
    private val keyMediaPause = 127
    private val keyMediaPlayPause = 85
    private val keyMediaStop = 86
    private val keyHeadsethook = 79
    private val keyVolumeUp = 24

    @Test
    fun `next and previous map one to one`() {
        assertEquals(87, MediaKeyMap.toSdk(keyMediaNext, false))
        assertEquals(88, MediaKeyMap.toSdk(keyMediaPrevious, true))
    }

    @Test
    fun `play pause toggles on the phone's playback state`() {
        assertEquals(
            "playing → the press must pause",
            127,
            MediaKeyMap.toSdk(keyMediaPlayPause, true)
        )
        assertEquals(
            "paused → the press must start playback",
            126,
            MediaKeyMap.toSdk(keyMediaPlayPause, false)
        )
    }

    @Test
    fun `headset hook behaves like play pause`() {
        assertEquals(127, MediaKeyMap.toSdk(keyHeadsethook, true))
        assertEquals(126, MediaKeyMap.toSdk(keyHeadsethook, false))
    }

    @Test
    fun `stop degrades to pause because the sdk has no stop key`() {
        assertEquals(127, MediaKeyMap.toSdk(keyMediaStop, false))
    }

    @Test
    fun `explicit play and pause pass through untouched`() {
        assertEquals(126, MediaKeyMap.toSdk(keyMediaPlay, true))
        assertEquals(127, MediaKeyMap.toSdk(keyMediaPause, true))
    }

    @Test
    fun `volume is not forwarded`() {
        assertEquals(MediaKeyMap.NONE, MediaKeyMap.toSdk(keyVolumeUp, true))
    }

    /**
     * The bug this guards: PLAY_PAUSE picks its target key from `musicPlaying`, and DOWN flips that
     * flag ("so a double tap does not send the same action twice"). Recomputing on UP therefore
     * produced the *opposite* key — DOWN(PLAY) + UP(PAUSE) for one press. A phone that consumes both
     * actions plays and immediately pauses, which the driver reads as "the button does nothing".
     */
    @Test
    fun `down and up of one press resolve to the same key`() {
        // Paused phone -> the press must start playback (126), and UP must reuse 126.
        val down = MediaKeyMap.resolve(keyMediaPlayPause, true, false, MediaKeyMap.NONE)
        assertEquals(126, down.sdkCode)
        assertEquals("DOWN must remember its choice for the matching UP", 126, down.nextHeldCode)

        // musicPlaying is now true (flipped by DOWN); a naive re-computation would give 127.
        val up = MediaKeyMap.resolve(keyMediaPlayPause, false, true, down.nextHeldCode)
        assertEquals("UP must not be re-translated", 126, up.sdkCode)
        assertEquals(MediaKeyMap.NONE, up.nextHeldCode)
    }

    @Test
    fun `down and up stay paired while the phone is playing`() {
        val down = MediaKeyMap.resolve(keyMediaPlayPause, true, true, MediaKeyMap.NONE)
        assertEquals(127, down.sdkCode)
        assertEquals(127, MediaKeyMap.resolve(keyMediaPlayPause, false, false, down.nextHeldCode).sdkCode)
    }

    @Test
    fun `headset hook and stop are paired the same way`() {
        val hook = MediaKeyMap.resolve(keyHeadsethook, true, false, MediaKeyMap.NONE)
        assertEquals(126, hook.sdkCode)
        assertEquals(126, MediaKeyMap.resolve(keyHeadsethook, false, true, hook.nextHeldCode).sdkCode)

        val stop = MediaKeyMap.resolve(keyMediaStop, true, true, MediaKeyMap.NONE)
        assertEquals(127, stop.sdkCode)
        assertEquals(127, MediaKeyMap.resolve(keyMediaStop, false, false, stop.nextHeldCode).sdkCode)
    }

    @Test
    fun `keys outside the play pause family never cache anything`() {
        val next = MediaKeyMap.resolve(keyMediaNext, true, false, MediaKeyMap.NONE)
        assertEquals(87, next.sdkCode)
        assertEquals(MediaKeyMap.NONE, next.nextHeldCode)

        // A stale cache from another key must not leak into an unrelated key's translation.
        val up = MediaKeyMap.resolve(keyMediaNext, false, false, 126)
        assertEquals(87, up.sdkCode)
        assertEquals(MediaKeyMap.NONE, up.nextHeldCode)
    }

    @Test
    fun `an up without a cached down still translates`() {
        // Missed DOWN (key delivered while the session was down): fall back to the playback state
        // rather than swallowing the key.
        assertEquals(126, MediaKeyMap.resolve(keyMediaPlayPause, false, false, MediaKeyMap.NONE).sdkCode)
        assertEquals(127, MediaKeyMap.resolve(keyMediaPlayPause, false, true, MediaKeyMap.NONE).sdkCode)
    }

    @Test
    fun `only the play pause family needs a latch`() {
        assertTrue(MediaKeyMap.isPlayPauseFamily(keyMediaPlayPause))
        assertTrue(MediaKeyMap.isPlayPauseFamily(keyHeadsethook))
        assertTrue(MediaKeyMap.isPlayPauseFamily(keyMediaStop))
        assertFalse(MediaKeyMap.isPlayPauseFamily(keyMediaNext))
        assertFalse(MediaKeyMap.isPlayPauseFamily(keyMediaPlay))
        assertFalse(MediaKeyMap.isPlayPauseFamily(keyVolumeUp))
    }
}
