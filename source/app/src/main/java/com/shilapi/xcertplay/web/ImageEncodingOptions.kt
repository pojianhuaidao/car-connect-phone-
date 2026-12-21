/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.web

/** One immutable snapshot per encoded image; quality is an encoder parameter, not a percentage. */
data class ImageEncodingOptions(val format: ImageFormat = ImageFormat.JPEG, val quality: Int = DEFAULT_QUALITY) {
    init { require(quality in QUALITY_RANGE) }

    companion object {
        const val DEFAULT_QUALITY = 75
        val QUALITY_RANGE = 1..100
        fun sanitizeQuality(value: Int) = value.takeIf { it in QUALITY_RANGE } ?: DEFAULT_QUALITY
    }
}
