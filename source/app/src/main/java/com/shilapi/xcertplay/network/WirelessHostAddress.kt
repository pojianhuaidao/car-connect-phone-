/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.network

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

internal fun wirelessHostAddress(addresses: List<InetAddress>, interfaceIndex: Int): InetAddress? {
    val selected = HotspotAddressPolicy.select(addresses.filter {
        it !is Inet6Address || interfaceIndex > 0
    }) ?: return null
    if (selected is Inet6Address && interfaceIndex > 0) {
        return Inet6Address.getByAddress(null, selected.address, interfaceIndex)
    }
    return selected
}
