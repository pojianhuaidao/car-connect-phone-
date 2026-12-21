package com.qplay.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the one judgement that decides when the "last frame" placeholder goes away.
 *
 * The placeholder is removed only once the projection surface really shows something, and the
 * signal is a downscaled `RGB_565` thumbnail. Getting it wrong is not a crash:
 *
 *  - **saying "content" too early** — the placeholder lifts off a blank surface, and the driver
 *    gets the black screen again, which is the whole bug being fixed;
 *  - **saying "no content" forever** — the mirror stays on a frozen frame. Not a crash, but the
 *    driver is looking at a still image while the phone is already showing something else.
 *
 * The trap is the alpha byte: `getPixels` hands back `ARGB_8888` and fills in alpha=255 for
 * `RGB_565`, so *every* pixel is non-zero — an unmasked `p != 0` test would always say "content".
 *
 * Only the pure static is covered: the PixelCopy plumbing needs an emulator.
 */
class LastFrameGrabberTest {

    /**
     * 一小块像素。刻意不用探测缩略图的真实尺寸 —— {@code hasContent} 判的是「有没有非黑像素」，
     * 与画布多大无关；钉住尺寸只会让将来调缩略图大小时白白改测试。
     */
    private fun pixels(fill: Int = 0): IntArray {
        val px = IntArray(4)
        if (fill != 0) {
            for (i in px.indices) px[i] = fill
        }
        return px
    }

    @Test
    fun `a blank surface has no content`() {
        assertFalse(LastFrameGrabber.hasContent(pixels()))
    }

    @Test
    fun `a rendered black frame is taken for a blank one`() {
        // getPixels 给 RGB_565 补的 alpha：真出画了但画面全黑，也算「没内容」。
        // 手机息屏时宁可留着最后一帧，也不要换成一张黑屏。
        assertFalse(LastFrameGrabber.hasContent(pixels(0xFF000000.toInt())))
    }

    @Test
    fun `any lit pixel means the picture is back`() {
        assertTrue(LastFrameGrabber.hasContent(pixels(0xFF102030.toInt())))
    }

    @Test
    fun `a single lit pixel among a black frame is enough`() {
        val px = pixels(0xFF000000.toInt())
        px[2] = 0xFF010101.toInt()   // 中间一个最暗的非黑像素
        assertTrue(LastFrameGrabber.hasContent(px))
    }

    @Test
    fun `garbage in is answered with no-content rather than a crash`() {
        assertFalse(LastFrameGrabber.hasContent(null))
        assertFalse(LastFrameGrabber.hasContent(IntArray(0)))
    }

    @Test
    fun `only the rgb bytes count, never the alpha byte`() {
        // alpha 非 0、RGB 全 0 → 就是那张还没出画的空白缩略图。
        assertFalse(LastFrameGrabber.hasContent(pixels(0xFF000000.toInt())))
        // 反过来只带 RGB、不带 alpha 也算内容（万一上游换了位图格式）。
        assertTrue(LastFrameGrabber.hasContent(pixels(0x00010203)))
    }
}
