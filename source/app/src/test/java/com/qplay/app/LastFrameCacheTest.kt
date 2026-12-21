package com.qplay.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the two things that make the "last frame" placeholder safe to show.
 *
 * The failure modes are not crashes, they are *wrong pixels*, which is why they belong in a test:
 *
 *  - **showing a stale frame** — the picture of the previous phone, or of the previous orientation,
 *    is worse than a black gap because the driver believes it. The driver taps where the mirror
 *    used to be and silently drives the wrong screen;
 *  - **never showing it** — a cache that invalidates on every benign event (unknown device id,
 *    unmeasured view, 0x0 sizes) is just a black screen with extra steps.
 *
 * Only the pure statics are covered: the rest of [LastFrameCache] owns an `android.graphics.Bitmap`
 * and needs an emulator.
 */
class LastFrameCacheTest {

    /**
     * 屏幕真实长边。以前它是 [LastFrameCache] 里的一个常量，在一台屏幕更长或更短的车机上
     * 必然失效（大了白吃内存、小了画面发虚），所以改由运行时量取后传入 —— 测试里显式给值，
     * 既覆盖大屏车机/平板，也覆盖小屏车机。
     */
    private val bigPanel = 2880      // 2880x1800 的平板 / 大屏车机
    private val smallPanel = 1024    // 1024x600 的低端小屏车机

    @Test
    fun `a canvas inside the cap keeps its size`() {
        assertArrayEquals(intArrayOf(1920, 720), LastFrameCache.fitSize(1920, 720, bigPanel))
        assertArrayEquals(intArrayOf(1080, 1920), LastFrameCache.fitSize(1080, 1920, bigPanel))
    }

    @Test
    fun `a normal car-headunit canvas keeps its size`() {
        assertArrayEquals(intArrayOf(1920, 720), LastFrameCache.fitSize(1920, 720, bigPanel))
        assertArrayEquals(intArrayOf(1920, 1080), LastFrameCache.fitSize(1920, 1080, bigPanel))
    }

    @Test
    fun `a full-resolution surface is cached at native size`() {
        // The placeholder is stretched to fill the screen, so anything smaller than the surface
        // is *upscaled* on the way back in — that is what made the first frame look soft.
        assertArrayEquals(intArrayOf(2880, 1800), LastFrameCache.fitSize(2880, 1800, bigPanel))
        assertArrayEquals(intArrayOf(1800, 2880), LastFrameCache.fitSize(1800, 2880, bigPanel))
    }

    @Test
    fun `the cap follows the panel, so a small head unit is not held to a big-panel budget`() {
        // 上限跟着屏幕走：小屏车机上 1024x600 就该原尺寸留存，而不是被一个写死的更大上限
        // 放过（那会白吃内存），也不该被更小的上限砍一刀（那会发虚）。
        assertArrayEquals(intArrayOf(1024, 600), LastFrameCache.fitSize(1024, 600, smallPanel))
        assertArrayEquals(intArrayOf(1024, 576), LastFrameCache.fitSize(2048, 1152, smallPanel))
    }

    @Test
    fun `a canvas over the cap is scaled down, long edge first`() {
        assertArrayEquals(intArrayOf(2880, 1620), LastFrameCache.fitSize(3840, 2160, bigPanel))
        assertArrayEquals(intArrayOf(1620, 2880), LastFrameCache.fitSize(2160, 3840, bigPanel))
    }

    @Test
    fun `scaled sizes are even, so RGB_565 resampling leaves no edge banding`() {
        // 2001 * 2880 / 4000 = 1440.72 -> rounds to 1441, which must be floored to an even number.
        assertArrayEquals(intArrayOf(2880, 1440), LastFrameCache.fitSize(4000, 2001, bigPanel))
    }

    @Test
    fun `a square surface hits the long-edge branch symmetrically`() {
        assertArrayEquals(intArrayOf(2880, 2880), LastFrameCache.fitSize(4000, 4000, bigPanel))
    }

    @Test
    fun `an odd edge survives untouched when no scaling happens`() {
        // 只有缩小才重采样，才需要偶数对齐；原尺寸留存时动它反而会引入一次多余的重采样。
        assertArrayEquals(intArrayOf(1921, 721), LastFrameCache.fitSize(1921, 721, bigPanel))
    }

    @Test
    fun `an unmeasured panel means no frame is cached yet, rather than a guessed one`() {
        // 屏幕还没量到 → 一张都不缓存。退回「猜一个常见分辨率」会把错误的尺寸写进占位图。
        assertArrayEquals(intArrayOf(0, 0), LastFrameCache.fitSize(1920, 720, 0))
        assertArrayEquals(intArrayOf(0, 0), LastFrameCache.fitSize(1920, 720, -1))
    }

    @Test
    fun `an unmeasurable surface produces no bitmap size at all`() {
        assertArrayEquals(intArrayOf(0, 0), LastFrameCache.fitSize(0, 0, bigPanel))
        assertArrayEquals(intArrayOf(0, 0), LastFrameCache.fitSize(-1, 720, bigPanel))
        assertArrayEquals(intArrayOf(0, 0), LastFrameCache.fitSize(1920, 0, bigPanel))
    }

    @Test
    fun `the cached max edge only ever grows, so one squeezed window cannot shrink the budget`() {
        // 多窗口下窗口被压缩时会量到一个偏小的值；已经按原尺寸缓存好的图不该因此被判超限。
        val cache = LastFrameCache(null)
        assertEquals(0, cache.maxEdge())
        cache.setMaxEdge(2880)
        cache.setMaxEdge(1024)
        assertEquals(2880, cache.maxEdge())
        cache.setMaxEdge(3840)      // 真的换到更大的屏 → 跟上去
        assertEquals(3840, cache.maxEdge())
    }

    @Test
    fun `nothing captured yet is stale`() {
        assertTrue(LastFrameCache.stale(1_000L, 0L))
    }

    @Test
    fun `a frame is stale once it passes the age limit`() {
        val limit = LastFrameCache.MAX_AGE_MS
        // Exactly at the limit it is still usable; one ms past it, it is not.
        assertFalse(LastFrameCache.stale(limit + 1L, 1L))
        assertTrue(LastFrameCache.stale(limit + 2L, 1L))
    }

    @Test
    fun `an uptime wrap is treated as stale rather than fresh`() {
        assertTrue(LastFrameCache.stale(0L, 5_000L))
    }

    @Test
    fun `switching phones drops the cached frame`() {
        assertTrue(LastFrameCache.deviceChanged("phone-A", "phone-B"))
        assertFalse(LastFrameCache.deviceChanged("phone-A", "phone-A"))
    }

    @Test
    fun `an unknown device id never drops the frame`() {
        // The SDK hands out null ids on some transitions. Guessing "the phone must have changed"
        // there would throw away a perfectly good placeholder.
        assertFalse(LastFrameCache.deviceChanged(null, "phone-A"))
        assertFalse(LastFrameCache.deviceChanged("phone-A", null))
    }

    @Test
    fun `an orientation flip drops the cached frame`() {
        assertTrue(LastFrameCache.sizeChanged(2880, 1800, 1800, 2880))
        // A different resolution in the same orientation stretches it, and a stretched mirror is
        // still misleading: taps land somewhere else than where the driver aimed.
        assertTrue(LastFrameCache.sizeChanged(1920, 720, 1280, 720))
    }

    @Test
    fun `coming back at the same size keeps the frame`() {
        assertFalse(LastFrameCache.sizeChanged(2880, 1800, 2880, 1800))
    }

    @Test
    fun `an unmeasured size cannot be compared, so the frame survives`() {
        // The view is not measured yet on the very first surfaceChanged; dropping there would mean
        // the placeholder is gone exactly when it is needed most.
        assertFalse(LastFrameCache.sizeChanged(0, 0, 2880, 1800))
        assertFalse(LastFrameCache.sizeChanged(2880, 1800, 0, 0))
    }

    @Test
    fun `an empty cache has nothing to invalidate`() {
        // Safe on the JVM: an empty cache short-circuits before it ever touches a Bitmap.
        val cache = LastFrameCache(null)
        assertFalse(cache.dropIfDeviceChanged("phone-B"))
        assertFalse(cache.dropIfSizeChanged(1800, 2880))
    }
}
