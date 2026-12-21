package com.andrerinas.openheadunit.hud

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.Display
import com.andrerinas.openheadunit.R
import com.andrerinas.openheadunit.cluster.ClusterDisplayLocator
import com.andrerinas.openheadunit.utils.Settings

/**
 * One gate check: a stable [id] the UI turns into a label, whether it passed, and the value that was
 * actually observed.
 *
 * [ok] is nullable so a check can carry pure context - an expected value, say - without dragging its
 * group's verdict down with it. The observed value matters as much as the verdict: "signature
 * mismatch" is only actionable once you can read the signature the unit actually reports.
 */
data class BydGateCheck(val id: String, val ok: Boolean?, val detail: String)

/** A named bundle of checks rendered as one block. [ok] is true unless a check actually failed. */
data class BydGateGroup(val id: String, val checks: List<BydGateCheck>) {
    val ok: Boolean get() = checks.none { it.ok == false }
}

/**
 * One probe result, already split into the two questions it answers.
 *
 * [environment] describes the unit and the install, [receiver] describes Channel A's target. The
 * split used to be an `environment` flag on [BydGateCheck] that defaulted to false, so a new
 * environment check written without the flag silently re-joined Channel A and moved that channel's
 * verdict. Two lists cannot be forgotten into the wrong bucket.
 */
internal data class BydProbe(
    val environment: List<BydGateCheck>,
    val receiver: List<BydGateCheck>,
) {
    val checks: List<BydGateCheck> get() = environment + receiver

    /** Everything a Channel A transmission depends on. */
    val ok: Boolean get() = checks.none { it.ok == false }
}

/** Pure text layout, so the report shape can be unit tested without an Android runtime. */
object BydReportFormatter {
    const val PASS = "\u2713"
    const val FAIL = "\u2717"
    const val INFO = "\u00b7"

    fun mark(ok: Boolean?): String = when (ok) {
        null -> INFO
        true -> PASS
        false -> FAIL
    }

    fun format(
        groups: List<BydGateGroup>,
        title: (String) -> String,
        label: (String) -> String,
    ): String = groups.joinToString("\n\n") { group ->
        val lines = group.checks.joinToString("\n") { check ->
            "${mark(check.ok)} ${label(check.id)}: ${check.detail}"
        }
        "${title(group.id)}\n$lines"
    }
}

private fun List<BydGateGroup>.usable(id: String): Boolean =
    firstOrNull { it.id == id }?.ok ?: false

private fun List<BydGateGroup>.check(groupId: String, checkId: String): Boolean? =
    firstOrNull { it.id == groupId }?.checks?.firstOrNull { it.id == checkId }?.ok

/**
 * The one place that decides which transports would actually run, and the only cache in front of it.
 *
 * [select] is the rule; [evaluate] is the runtime entry point. The runtime
 * ([BydNavigationOutputs.available]) and the diagnostics screen both go through here, so a report
 * cannot name a channel the scheduler never starts.
 */
internal object BydChannelSelection {
    /** Re-read this often: the settings list asks on every rebuild, the diagnostics screen on demand. */
    private const val TTL_MS = 1_500L

    private var atMs = 0L
    private var value: List<String>? = null

    /**
     * Channels that would transmit, in the order [BydNavigationOutputs.start] selects them.
     *
     * API 28 is a hard floor: below it nothing in the stack can be probed, so nothing is reported,
     * even if a fallback service happens to be installed.
     */
    fun select(
        sdkOk: Boolean,
        firmwareOk: Boolean,
        standaloneOk: Boolean,
        amapOk: Boolean,
        someipOk: Boolean,
    ): List<String> = when {
        !sdkOk -> emptyList()
        firmwareOk && standaloneOk -> listOf(BydChannelDiagnostics.GROUP_STANDALONE)
        else -> listOfNotNull(
            BydChannelDiagnostics.GROUP_AMAP.takeIf { amapOk },
            BydChannelDiagnostics.GROUP_SOME_IP.takeIf { someipOk },
        )
    }

    /**
     * [select] over one fresh gate collection, cached for [TTL_MS].
     *
     * The gates themselves come from [BydChannelDiagnostics.collectGates], so there is exactly one
     * derivation of "which channels" and one of "which checks feed it" - the two halves that used to
     * drift apart between the runtime and the report.
     */
    fun evaluate(context: Context): List<String> = synchronized(this) {
        val cached = value
        if (cached != null && SystemClock.elapsedRealtime() - atMs < TTL_MS) return cached
        // Probing is read-only diagnostics on an optional feature. A ROM quirk (null collections,
        // a throwing PackageManager) must hide the HUD switch, never crash the app on startup.
        val fresh = runCatching {
            BydChannelDiagnostics.activeChannels(BydChannelDiagnostics.collectGates(context))
        }.onFailure { t ->
            Log.w("DiAuto-BYD", "channel probe failed -> no channel: ${t.javaClass.simpleName}", t)
        }.getOrDefault(emptyList())
        return fresh.also { value = it; atMs = SystemClock.elapsedRealtime() }
    }

    /** Drops the cached answer, so the next [evaluate] re-probes instead of trusting a 1.5s-old one. */
    fun invalidate() = synchronized(this) { value = null }
}

/** Why the HUD switch is missing, as a closed set the renderer only maps to strings. */
internal enum class BydVerdict {
    ApiTooLow,
    StandaloneAvailable,
    FallbackOnly,
    PackageNotAllowed,
    FirmwareMismatch,
    ReceiverUnavailable,
}

/**
 * The one branch order behind the report's "verdict" line.
 *
 * Every branch implies a different action: upgrade the unit, reinstall the right build, flash a
 * supported firmware, or accept that this car has no BYD output. Kept free of `Context` so the order
 * itself can be unit tested - the renderer only maps [BydVerdict] to a string resource.
 */
internal object BydVerdictPolicy {
    fun of(groups: List<BydGateGroup>, channels: List<String>): BydVerdict = when {
        groups.check(BydChannelDiagnostics.GROUP_FIRMWARE, "sdk") != true -> BydVerdict.ApiTooLow
        channels.contains(BydChannelDiagnostics.GROUP_STANDALONE) -> BydVerdict.StandaloneAvailable
        channels.isNotEmpty() -> BydVerdict.FallbackOnly
        // A build whose own package is not allowed is a packaging mistake, not a property of the car;
        // reporting it as "the stock receiver is missing" sends the owner to the wrong problem.
        groups.check(BydChannelDiagnostics.GROUP_FIRMWARE, "package") != true -> BydVerdict.PackageNotAllowed
        groups.check(BydChannelDiagnostics.GROUP_FIRMWARE, "fingerprint") != true -> BydVerdict.FirmwareMismatch
        else -> BydVerdict.ReceiverUnavailable
    }
}

/**
 * Renders the BYD output gates as text so an owner can see why the HUD switch is hidden without a
 * rebuild. Every value shown comes from the same probe the gate itself reads, so the screen can
 * never describe a rule other than the one being enforced.
 */
object BydChannelDiagnostics {
    const val GROUP_FIRMWARE = "firmware"
    const val GROUP_STANDALONE = "standaloneReceiver"
    const val GROUP_SOME_IP = "windshieldHud"
    const val GROUP_AMAP = "amapBroadcast"
    const val GROUP_CLUSTER = "clusterScreen"

    /**
     * The gates that decide which transports exist - no display queries, so the settings list can
     * derive availability without paying for the cluster probe.
     */
    internal fun collectGates(context: Context): List<BydGateGroup> {
        val app = context.applicationContext
        // Same probe the gate reads, so a 1.5s-old verdict can never disagree with the screen.
        val probe = BydStandaloneHudOutput.probeCached(app)
        return listOf(
            BydGateGroup(GROUP_FIRMWARE, probe.environment),
            BydGateGroup(GROUP_STANDALONE, probe.receiver),
            BydGateGroup(GROUP_SOME_IP, BydNavigationOutputs.probeSomeIp(app)),
            BydGateGroup(GROUP_AMAP, BydNavigationOutputs.probeAmap(app)),
        )
    }

    /** The whole report: the gates, plus the one probe that describes the cluster display. */
    fun collect(context: Context): List<BydGateGroup> =
        collectGates(context) + BydGateGroup(GROUP_CLUSTER, clusterChecks(context.applicationContext))

    /**
     * Channels that would actually transmit, derived from a report. The runtime goes through
     * [BydChannelSelection.evaluate], which is this same function over a fresh [collectGates]; it
     * stays public so a report already in hand can be read without re-probing.
     */
    fun activeChannels(groups: List<BydGateGroup>): List<String> = BydChannelSelection.select(
        sdkOk = groups.check(GROUP_FIRMWARE, "sdk") == true,
        firmwareOk = groups.usable(GROUP_FIRMWARE),
        standaloneOk = groups.usable(GROUP_STANDALONE),
        amapOk = groups.usable(GROUP_AMAP),
        someipOk = groups.usable(GROUP_SOME_IP),
    )

    /** The whole report as one copyable block: a verdict header, then every gate with its value. */
    fun render(context: Context): String {
        // The owner opened this screen to see the unit as it is right now; the settings list is the
        // only caller that can live with the 1.5s probe cache.
        BydStandaloneHudOutput.invalidateProbe()
        BydChannelSelection.invalidate()
        val groups = collect(context)
        val channels = activeChannels(groups)
        val header = listOf(
            context.getString(
                R.string.byd_diag_channels,
                if (channels.isEmpty()) context.getString(R.string.byd_diag_channel_none)
                else channels.joinToString(", ") { context.getString(groupTitle(it)) },
            ),
            // One switch line, three states. A hidden switch reported as "off" sends the owner
            // looking for a control that is not there, and a separate visibility line said the same
            // thing a second time under a different label.
            settingLine(context, channels.isNotEmpty()),
            context.getString(R.string.byd_diag_device, deviceIdentity()),
            context.getString(R.string.byd_diag_verdict, context.getString(verdictRes(groups, channels))),
        ).joinToString("\n")
        val body = BydReportFormatter.format(
            groups,
            title = { context.getString(groupTitle(it)) },
            label = { context.getString(checkLabel(it)) },
        )
        return "$header\n\n$body"
    }

    /**
     * A hidden switch reported as "off" sends the owner looking for a control that is not there.
     * The three states are distinct and say so.
     */
    private fun settingLine(context: Context, enabled: Boolean): String = when {
        !enabled -> context.getString(R.string.byd_diag_setting_hidden)
        Settings(context).bydNavigationEnabled ->
            context.getString(R.string.byd_diag_setting, context.getString(R.string.byd_diag_on))
        else -> context.getString(R.string.byd_diag_setting, context.getString(R.string.byd_diag_off))
    }

    /** Manufacturer/model/device, so a report can answer "did I install this on the right unit?". */
    private fun deviceIdentity(): String {
        val vendor = Build.MANUFACTURER.orEmpty().ifBlank { "unknown" }
        val model = Build.MODEL.orEmpty().ifBlank { "unknown" }
        val device = Build.DEVICE.orEmpty().ifBlank { "unknown" }
        return "$vendor $model ($device, API ${Build.VERSION.SDK_INT})"
    }

    /**
     * Maps the policy's verdict onto a string. The policy decides, this only translates, so the
     * branch order stays testable without an Android runtime.
     */
    private fun verdictRes(groups: List<BydGateGroup>, channels: List<String>): Int =
        when (BydVerdictPolicy.of(groups, channels)) {
            BydVerdict.ApiTooLow -> R.string.byd_diag_verdict_api
            BydVerdict.StandaloneAvailable -> R.string.byd_diag_verdict_standalone
            BydVerdict.FallbackOnly -> R.string.byd_diag_verdict_fallback
            BydVerdict.PackageNotAllowed -> R.string.byd_diag_verdict_package
            BydVerdict.FirmwareMismatch -> R.string.byd_diag_verdict_firmware
            BydVerdict.ReceiverUnavailable -> R.string.byd_diag_verdict_receiver
        }

    /**
     * Two lines on purpose: "no secondary display" and "a display exists but the window manager
     * keeps it to itself" need different fixes, and a single line could only say `none`.
     */
    private fun clusterChecks(context: Context): List<BydGateCheck> {
        val shared = ClusterDisplayLocator.describeDetailed(context)
        val sharedOk = shared != "none"
        val others = ClusterDisplayLocator.allCandidates(context)
            .filter { it.display.displayId != Display.DEFAULT_DISPLAY }
        val detail = when {
            sharedOk -> shared
            others.isNotEmpty() -> context.getString(R.string.byd_diag_cluster_unshared, others.size)
            else -> "none"
        }
        return listOf(
            BydGateCheck("clusterDisplays", sharedOk, detail),
            BydGateCheck("clusterAllDisplays", null, ClusterDisplayLocator.describeAll(context)),
        )
    }

    private fun groupTitle(id: String): Int = when (id) {
        GROUP_FIRMWARE -> R.string.byd_diag_group_firmware
        GROUP_STANDALONE -> R.string.byd_diag_group_standalone
        GROUP_SOME_IP -> R.string.byd_diag_group_someip
        GROUP_AMAP -> R.string.byd_diag_group_amap
        GROUP_CLUSTER -> R.string.byd_diag_group_cluster
        else -> R.string.byd_diag_group_other
    }

    private fun checkLabel(id: String): Int = when (id) {
        "sdk" -> R.string.byd_diag_sdk
        "package" -> R.string.byd_diag_package
        "appSignature" -> R.string.byd_diag_app_signature
        "fingerprint" -> R.string.byd_diag_fingerprint
        "fingerprintExpected" -> R.string.byd_diag_fingerprint_expected
        "clusterDebugInstalled" -> R.string.byd_diag_clusterdebug_installed
        "clusterDebugVersion" -> R.string.byd_diag_clusterdebug_version
        "clusterDebugSystem" -> R.string.byd_diag_clusterdebug_system
        "clusterDebugSignature" -> R.string.byd_diag_clusterdebug_signature
        "receiverEnabled" -> R.string.byd_diag_receiver_enabled
        "receiverExported" -> R.string.byd_diag_receiver_exported
        "receiverPermission" -> R.string.byd_diag_receiver_permission
        "someIpService" -> R.string.byd_diag_someip
        "someIpComponent" -> R.string.byd_diag_someip_service
        "amapService" -> R.string.byd_diag_amap
        "amapReceiver" -> R.string.byd_diag_amap_receiver
        "clusterDisplays" -> R.string.byd_diag_cluster_displays
        "clusterAllDisplays" -> R.string.byd_diag_cluster_all_displays
        else -> R.string.byd_diag_group_other
    }
}
