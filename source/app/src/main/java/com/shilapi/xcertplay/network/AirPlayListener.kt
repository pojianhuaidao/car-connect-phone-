/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.network

import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/** Keeps the bound socket, so selecting an available port cannot race with another listener. */
internal fun bindAirPlayListener(
    address: InetAddress,
    preferredPort: Int,
    socketFactory: () -> ServerSocket = ::ServerSocket,
): ServerSocket {
    require(preferredPort in 0..65535) { "AirPlay port must be in 0..65535" }

    fun bind(port: Int): ServerSocket {
        val server = socketFactory()
        try {
            server.bind(InetSocketAddress(address, port))
            return server
        } catch (error: Exception) {
            try {
                server.close()
            } catch (closeError: Exception) {
                if (closeError !== error) error.addSuppressed(closeError)
            }
            throw error
        }
    }

    return try {
        bind(preferredPort)
    } catch (original: BindException) {
        if (preferredPort == 0) throw original
        try {
            // Keep the same interface/address. A missing address still fails instead of
            // silently exposing the listener on every network interface.
            bind(0)
        } catch (fallback: Exception) {
            if (fallback !== original) fallback.addSuppressed(original)
            throw fallback
        }
    }
}
