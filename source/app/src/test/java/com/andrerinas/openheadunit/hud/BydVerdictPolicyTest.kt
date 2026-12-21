package com.andrerinas.openheadunit.hud

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The verdict line is the only part of the report a user acts on, so its branch order is pinned
 * here instead of being inferred from a screenshot. [BydVerdictPolicy] takes no `Context` for
 * exactly this reason.
 */
class BydVerdictPolicyTest {

    private fun check(id: String, ok: Boolean?) = BydGateCheck(id, ok, ok.toString())

    private fun firmware(
        sdk: Boolean = true,
        packageName: Boolean = true,
        fingerprint: Boolean = true,
    ) = BydGateGroup(
        BydChannelDiagnostics.GROUP_FIRMWARE,
        listOf(
            check("sdk", sdk),
            check("package", packageName),
            check("fingerprint", fingerprint),
        ),
    )

    private fun groups(vararg extra: BydGateGroup) = listOf(firmware()) + extra

    private fun verdict(groups: List<BydGateGroup>, channels: List<String>) = BydVerdictPolicy.of(groups, channels)

    @Test
    fun `an unprobeable platform is reported before anything else`() {
        assertEquals(
            BydVerdict.ApiTooLow,
            verdict(listOf(firmware(sdk = false)), emptyList()),
        )
    }

    @Test
    fun `a usable channel A says so`() {
        assertEquals(
            BydVerdict.StandaloneAvailable,
            verdict(groups(), listOf(BydChannelDiagnostics.GROUP_STANDALONE)),
        )
    }

    @Test
    fun `falling back to B or C is named as a fallback, not as a failure`() {
        assertEquals(
            BydVerdict.FallbackOnly,
            verdict(groups(), listOf(BydChannelDiagnostics.GROUP_AMAP, BydChannelDiagnostics.GROUP_SOME_IP)),
        )
    }

    @Test
    fun `a disallowed package is a packaging problem, not a property of the car`() {
        // Fingerprint matches and the stock receiver may well exist; the build identity is the cause.
        assertEquals(
            BydVerdict.PackageNotAllowed,
            verdict(listOf(firmware(packageName = false)), emptyList()),
        )
    }

    @Test
    fun `a firmware that is not a validated BYD build is called out as such`() {
        assertEquals(
            BydVerdict.FirmwareMismatch,
            verdict(listOf(firmware(fingerprint = false)), emptyList()),
        )
    }

    @Test
    fun `firmware and package matching leaves the receiver as the only suspect`() {
        assertEquals(BydVerdict.ReceiverUnavailable, verdict(groups(), emptyList()))
    }

    @Test
    fun `a report with no firmware group cannot claim the receiver is the problem`() {
        // A group missing from the report counts as unusable (see BydChannelDiagnosticsTest), so the
        // package check reads as "not true" rather than as "passed".
        assertEquals(
            BydVerdict.ApiTooLow,
            verdict(listOf(BydGateGroup(BydChannelDiagnostics.GROUP_AMAP, emptyList())), emptyList()),
        )
    }
}
