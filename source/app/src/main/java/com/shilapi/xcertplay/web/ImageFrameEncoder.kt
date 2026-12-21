/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.web

import java.io.ByteArrayOutputStream

/** Reuse staging storage, but publish immutable bytes. A failed WebP encoder stays on JPEG. */
class ImageFrameEncoder {
    private val output = ByteArrayOutputStream()
    private var webpFailed = false

    fun encode(options: ImageEncodingOptions, compress: (ImageFormat, Int, ByteArrayOutputStream) -> Boolean): Pair<ByteArray, ImageFormat> {
        var format = if (webpFailed) ImageFormat.JPEG else options.format
        output.reset()
        val encoded = try { compress(format, options.quality, output) } catch (error: Exception) {
            if (format == ImageFormat.JPEG) throw error
            false
        }
        if (!encoded && format == ImageFormat.WEBP) {
            webpFailed = true; format = ImageFormat.JPEG; output.reset()
            check(compress(format, options.quality, output)) { "JPEG encoding failed" }
        } else check(encoded) { "JPEG encoding failed" }
        return output.toByteArray() to format
    }
}
