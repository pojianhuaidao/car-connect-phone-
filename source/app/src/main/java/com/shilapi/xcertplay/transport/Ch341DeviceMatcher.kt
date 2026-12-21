/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.transport

/** A USB identity explicitly allowed by the product or deployment configuration. */
data class UsbDeviceId(val vendorId: Int, val productId: Int)

/**
 * Matches only configured CH341 USB identities. There is intentionally no built-in VID/PID:
 * deployed CH341 hardware must be identified on the target unit first.
 */
class Ch341DeviceMatcher(allowedDevices: Collection<UsbDeviceId>) {
    private val allowedDevices = allowedDevices.toSet()

    fun matches(vendorId: Int, productId: Int): Boolean =
        UsbDeviceId(vendorId, productId) in allowedDevices
}
