/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.hud

/** Shared wire contract; keep DiPlay and DiAuto copies identical apart from their package. */
internal object BydHudProtocol {
    const val SERVICE_TOPIC = 0x000B010A00010000L
    const val NAVIGATION_TOPIC = 0x0004010A00018001L
    const val REPEAT_MILLIS = 300L
    fun serviceStarted(code: Int): Boolean = code == 0 || code == 13
    fun eventAccepted(code: Int): Boolean = code == 0
}
