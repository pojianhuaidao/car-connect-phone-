package com.qplay.app

import com.qplay.app.SurfaceBindPolicy.Bind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins when a `surfaceChanged` size is worth binding immediately.
 *
 * Two opposite failures are guarded here:
 *
 *  - **binding too much** — coming back from the car launcher reports 1800x2880 first and 2880x1800
 *    ~700 ms later; binding both swaps the decoder's output surface twice inside a second and each
 *    swap waits for a keyframe (the multi-second black on that path);
 *  - **binding too little** — the negotiated canvas is normalised "long side first", so on a portrait
 *    panel the real surface contradicts it *every* time. Without the "already bound once" escape
 *    hatch such a unit would pay the settle delay on every size change, and a zero-size fallback
 *    would leave it permanently black.
 */
class SurfaceBindPolicyTest {

    private val landscapeW = 2880
    private val landscapeH = 1800

    @Test
    fun `the final landscape size of a fresh surface binds at once`() {
        assertEquals(
            Bind.BIND_NOW,
            SurfaceBindPolicy.decide(landscapeW, landscapeH, false, landscapeW, landscapeH)
        )
    }

    @Test
    fun `the portrait size reported first on re-entry is deferred`() {
        // 1800x2880 arrives before the real 2880x1800: wait for the final one.
        assertEquals(
            Bind.DEFER_FOR_SETTLE,
            SurfaceBindPolicy.decide(1800, 2880, false, landscapeW, landscapeH)
        )
    }

    @Test
    fun `an invalid size is never bound`() {
        assertEquals(Bind.DEFER_FOR_SETTLE, SurfaceBindPolicy.decide(0, 0, false, landscapeW, landscapeH))
        assertEquals(Bind.DEFER_FOR_SETTLE, SurfaceBindPolicy.decide(1920, 0, true, landscapeW, landscapeH))
        assertEquals(Bind.DEFER_FOR_SETTLE, SurfaceBindPolicy.decide(-1, 720, true, landscapeW, landscapeH))
    }

    @Test
    fun `a surface that already bound once binds immediately`() {
        // Portrait panel: the negotiated canvas is "landscape" (long side first) while the real
        // surface is portrait. The first bind may wait for the settle window, but every later size
        // change is a real change and must bind at once.
        assertEquals(
            Bind.BIND_NOW,
            SurfaceBindPolicy.decide(1080, 1920, true, 1920, 1080)
        )
    }

    @Test
    fun `square canvases never contradict`() {
        assertFalse(SurfaceBindPolicy.contradicts(1024, 1024, landscapeW, landscapeH))
        assertFalse(SurfaceBindPolicy.contradicts(1080, 1920, 1024, 1024))
        assertEquals(
            Bind.BIND_NOW,
            SurfaceBindPolicy.decide(1080, 1920, false, 1024, 1024)
        )
    }

    @Test
    fun `contradiction is about orientation only`() {
        assertTrue(SurfaceBindPolicy.contradicts(1800, 2880, landscapeW, landscapeH))
        assertFalse(SurfaceBindPolicy.contradicts(1920, 1080, landscapeW, landscapeH))
        // Same orientation, different aspect ratio: perfectly normal, bind it.
        assertFalse(SurfaceBindPolicy.contradicts(2880, 1800, 1920, 720))
    }

    // ------------------------------------------------------------------
    // 兜底绑定的尺寸从哪儿来
    //
    // 兜底是在 1.2 秒之后才执行的，那时 Surface / View 早已是终态；用回调当时的快照去绑，
    // 就是把过渡态的竖屏尺寸绑上去，终态一到又要换一次输出面、再等一个关键帧
    // （历史上「黑 5 秒」的复现路径）。所以这里问的是「此刻」的真实尺寸。
    // ------------------------------------------------------------------

    @Test
    fun `the live surface frame wins over the stale callback size`() {
        // surfaceChanged 报的是过渡态竖屏，但此刻 Surface 已经是终态横屏了。
        assertArrayEquals(
            intArrayOf(landscapeW, landscapeH),
            SurfaceBindPolicy.pickFallbackSize(landscapeW, landscapeH, 0, 0, 1800, 2880, landscapeW, landscapeH)
        )
    }

    @Test
    fun `a measured view is used when the surface frame is not readable yet`() {
        assertArrayEquals(
            intArrayOf(landscapeW, landscapeH),
            SurfaceBindPolicy.pickFallbackSize(0, 0, landscapeW, landscapeH, 1800, 2880, landscapeW, landscapeH)
        )
    }

    @Test
    fun `a contradicting size is still better than no size at all`() {
        // 三个候选全是竖屏（与协商画布矛盾）：宁可方向暂时不对，也不能拿 0x0 去把屏幕留黑。
        assertArrayEquals(
            intArrayOf(1800, 2880),
            SurfaceBindPolicy.pickFallbackSize(1800, 2880, 0, 0, 1800, 2880, landscapeW, landscapeH)
        )
    }

    @Test
    fun `the negotiated canvas is the last resort`() {
        assertArrayEquals(
            intArrayOf(1920, 720),
            SurfaceBindPolicy.pickFallbackSize(0, 0, 0, 0, 0, 0, 1920, 720)
        )
    }

    @Test
    fun `a fallback size is never negative`() {
        assertArrayEquals(
            intArrayOf(0, 0),
            SurfaceBindPolicy.pickFallbackSize(-1, -1, -1, -1, -1, -1, 0, 0)
        )
    }
}
