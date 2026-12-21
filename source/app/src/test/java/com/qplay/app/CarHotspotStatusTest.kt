package com.qplay.app

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [CarHotspotStatus] 纯判定口径（G1）：三级回退与原始值映射，任何 ROM 差异都从这里兜住。
 */
class CarHotspotStatusTest {

    @Test
    fun `raw 13 is enabled`() {
        assertEquals(HotspotState.ENABLED, CarHotspotStatus.fromRawState(13))
    }

    @Test
    fun `raw 11 and 10 are disabled`() {
        assertEquals(HotspotState.DISABLED, CarHotspotStatus.fromRawState(11))
        assertEquals(HotspotState.DISABLED, CarHotspotStatus.fromRawState(10))
    }

    @Test
    fun `raw 12 enabling is unknown - transitioning state must not read as off`() {
        assertEquals(HotspotState.UNKNOWN, CarHotspotStatus.fromRawState(12))
    }

    @Test
    fun `garbage raw values are unknown`() {
        assertEquals(HotspotState.UNKNOWN, CarHotspotStatus.fromRawState(-1))
        assertEquals(HotspotState.UNKNOWN, CarHotspotStatus.fromRawState(0))
        assertEquals(HotspotState.UNKNOWN, CarHotspotStatus.fromRawState(99))
    }

    @Test
    fun `sticky extra null is unknown - missing broadcast must not block`() {
        assertEquals(HotspotState.UNKNOWN, CarHotspotStatus.fromStickyExtra(null))
        assertEquals(HotspotState.ENABLED, CarHotspotStatus.fromStickyExtra(13))
    }

    @Test
    fun `resolve prefers first non-unknown level`() {
        assertEquals(
            HotspotState.DISABLED,
            CarHotspotStatus.resolve(HotspotState.UNKNOWN, HotspotState.DISABLED, HotspotState.ENABLED)
        )
    }

    @Test
    fun `resolve falls through to last level`() {
        assertEquals(
            HotspotState.ENABLED,
            CarHotspotStatus.resolve(HotspotState.UNKNOWN, HotspotState.UNKNOWN, HotspotState.ENABLED)
        )
    }

    @Test
    fun `resolve all unknown stays unknown - never a hard failure`() {
        assertEquals(
            HotspotState.UNKNOWN,
            CarHotspotStatus.resolve(HotspotState.UNKNOWN, HotspotState.UNKNOWN, HotspotState.UNKNOWN)
        )
    }

    @Test
    fun `first level wins over later contradiction`() {
        assertEquals(
            HotspotState.ENABLED,
            CarHotspotStatus.resolve(HotspotState.ENABLED, HotspotState.DISABLED, HotspotState.UNKNOWN)
        )
    }
}
