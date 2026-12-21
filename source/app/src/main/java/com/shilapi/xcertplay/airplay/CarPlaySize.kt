/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.airplay

import com.andrerinas.openheadunit.R as UiR

/**
 * The single user-facing CarPlay size. iOS keeps controls at a fixed physical size, so the size is
 * expressed as the physical screen width reported to the iPhone: a wider screen gets smaller
 * controls.
 */
enum class CarPlaySize(
    @param:androidx.annotation.StringRes val labelRes: Int,
    val widthMillimeters: Int,
) {
    LARGE(UiR.string.host_large, 250),
    MEDIUM(UiR.string.host_medium, 300),
    SMALL(UiR.string.host_small, 350);

    companion object {
        val DEFAULT = MEDIUM

        /** Maps any stored width, including values from older builds, to the nearest preset. */
        fun fromWidthMillimeters(millimeters: Int): CarPlaySize =
            entries.minBy { kotlin.math.abs(it.widthMillimeters - millimeters) }
    }
}
