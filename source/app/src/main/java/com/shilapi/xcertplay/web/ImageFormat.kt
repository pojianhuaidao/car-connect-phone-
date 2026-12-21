/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.web

import android.graphics.Bitmap
import android.os.Build

/** Still-image formats negotiated independently of the video transport. */
enum class ImageFormat(val wireId: Int, val mime: String) {
    JPEG(1, "image/jpeg"), WEBP(2, "image/webp");

    @Suppress("DEPRECATION")
    val compression: Bitmap.CompressFormat
        get() = when (this) {
            JPEG -> Bitmap.CompressFormat.JPEG
            WEBP -> if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        }
}
