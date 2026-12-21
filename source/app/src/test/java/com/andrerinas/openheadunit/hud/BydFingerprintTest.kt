package com.andrerinas.openheadunit.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BydFingerprintTest {

    @Test
    fun `the validated firmware matches itself`() {
        assertTrue(BydFingerprint.matches(BydFingerprint.EXPECTED))
    }

    @Test
    fun `the unit that produced the 2026-10 diagnostics differs at the brand segment`() {
        val actual = "qti/trinket/trinket:10/QKQ1.200816.002/eng.build.20260124.012802:user/release-key"
        assertFalse(BydFingerprint.matches(actual))
        // Segment 1 is the brand: "qti" is a Qualcomm reference build, not a DiLink image.
        assertEquals("segment 1 \"qti\" != \"BYD-AUTO\"", BydFingerprint.diff(actual))
    }

    @Test
    fun `an ota that only moves the incremental names segment 5`() {
        val actual = BydFingerprint.EXPECTED.replace("eng.build20260722.221155", "eng.build20260901.101010")
        assertEquals(
            "segment 5 \"eng.build20260901.101010:user\" != \"eng.build20260722.221155:user\"",
            BydFingerprint.diff(actual),
        )
    }

    @Test
    fun `a truncated fingerprint says which segment is missing`() {
        assertEquals("segment 3 missing", BydFingerprint.diff("BYD-AUTO/IVI"))
    }

    @Test
    fun `a longer fingerprint says which segment is unexpected`() {
        assertEquals("segment 7 unexpected", BydFingerprint.diff(BydFingerprint.EXPECTED + "/extra"))
    }
}
