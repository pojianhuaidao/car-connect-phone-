/*
 * Derived from DiPlay (https://github.com/shihabal3amri/DiPlay) / xcertplay (https://github.com/5415/xcertplay),
 * licensed under the GNU General Public License v3.0 (see licenses/GPL-3.0.txt).
 * Modified for DPCar 0.1.0 (2026-12-18): rebrand, resource cleanup, build integration.
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.network.WirelessStartupPolicy

/** A stable session or explicit reconnect resets the bounded startup retry allowance. */
internal class WirelessRecoveryBudget(private val maximum: Int = WirelessStartupPolicy.MAX_STARTUP_RETRIES) {
    private var attempts = 0
    @Synchronized fun retry(): Boolean = if (attempts < maximum) { attempts++; true } else false
    @Synchronized fun reset() { attempts = 0 }
}
