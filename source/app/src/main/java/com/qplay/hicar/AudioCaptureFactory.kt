package com.qplay.hicar

import android.content.Context

/**
 * OpenHC 原版用调试源集里的实现抓音频包；QPlay 集成版不需要这条调试通道，统一给空实现。
 */
internal object AudioCaptureFactory {
    fun create(@Suppress("UNUSED_PARAMETER") context: Context,
               @Suppress("UNUSED_PARAMETER") attemptId: Int): AudioCapture = AudioCapture.None
}
