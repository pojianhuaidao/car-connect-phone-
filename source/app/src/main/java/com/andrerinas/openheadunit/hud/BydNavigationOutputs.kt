package com.andrerinas.openheadunit.hud

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.util.Log
import com.andrerinas.openheadunit.utils.Settings
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Some aftermarket ROMs (alps 8227L_demo / fake Android 8 Go on API 23) return **null** from
 * PackageManager list queries instead of an empty list. `runCatching` only covers thrown
 * exceptions, and `Result.getOrDefault` does not replace a successful null, so the null must be
 * collapsed explicitly before any `isEmpty`/`isNotEmpty` call. See BydNavigationOutputsTest.
 */
internal fun resolveReceivers(query: () -> List<ResolveInfo>?): List<ResolveInfo> =
    runCatching { query() }.getOrNull() ?: emptyList()

object BydNavigationOutputs {
    private const val AMAP_PACKAGE = BydClusterOutput.PACKAGE
    private const val SOMEIP_PACKAGE = BydHudBridge.SOMEIP_PACKAGE

    private val latest = LatestNavigationOutput()
    @Volatile private var active = false
    // While a debug synthetic sequence runs, the scheduled outputs must not overwrite it.
    @Volatile internal var syntheticHold = false
    private var initialized = false

    /**
     * Recover a journaled interrupted output when the app opens, even before a phone reconnects.
     *
     * BYD HUD is an optional transport. Some aftermarket head units (alps 8227L_demo / fake
     * Android 8 Go on API 23) return null from PackageManager queries instead of an empty list,
     * so a probe failure must degrade to "no channel" rather than take down MainActivity.onCreate.
     */
    fun onAppOpened(context: Context) {
        runCatching { if (available(context)) start(context) }
            .onFailure { Log.w("DiAuto-BYD", "onAppOpened skipped: ${it.javaClass.simpleName}", it) }
    }
    fun setDiagnosticHold(hold: Boolean) { BydStandaloneHudOutput.syntheticHold = hold }

    /**
     * Whether the settings screen should offer the HUD switch at all.
     *
     * Delegates to [BydChannelSelection.evaluate], the same call [start] makes and the same rule
     * [BydChannelDiagnostics] renders. This used to be a second, hand-maintained predicate here.
     */
    fun available(context: Context): Boolean = BydChannelSelection.evaluate(context).isNotEmpty()

    /**
     * The SOME/IP gateway that drives the windshield HUD.
     *
     * The package check is the gate. The component check is reported only: `getServiceInfo` cannot
     * tell "the class was renamed by an OTA" from "the component is disabled until something binds
     * it", and closing the channel on that ambiguity would turn a diagnostic into an outage.
     */
    internal fun probeSomeIp(context: Context): List<BydGateCheck> {
        val manager = context.packageManager
        val installed = runCatching { manager.getPackageInfo(SOMEIP_PACKAGE, 0) }.isSuccess
        val component = ComponentName(SOMEIP_PACKAGE, BydHudBridge.SOMEIP_CLASS)
        val service = runCatching { manager.getServiceInfo(component, 0) }.getOrNull()
        val usable = service != null && service.enabled && service.exported
        return listOf(
            BydGateCheck("someIpService", installed, SOMEIP_PACKAGE),
            BydGateCheck(
                "someIpComponent",
                if (usable) true else null,
                service?.let { "enabled=${it.enabled} exported=${it.exported}" } ?: "not found",
            ),
        )
    }

    /**
     * BYD's own map service, which accepts the instrument-cluster navigation broadcast.
     *
     * Same split as [probeSomeIp]: the package is the gate, the receiver resolution is information.
     * `queryBroadcastReceivers` only sees manifest-declared receivers plus the dynamic receivers of
     * running processes, and a navigation service that registers its receiver in `onCreate` is
     * invisible here until it is started - so an empty result must not read as "this car cannot".
     */
    internal fun probeAmap(context: Context): List<BydGateCheck> {
        val manager = context.packageManager
        val installed = runCatching { manager.getPackageInfo(AMAP_PACKAGE, 0) }.isSuccess
        val intent = Intent(BydClusterOutput.ACTION).setPackage(AMAP_PACKAGE)
        // Null-safe: queryBroadcastReceivers returns null on some aftermarket ROMs.
        @Suppress("DEPRECATION")
        val receivers = resolveReceivers { manager.queryBroadcastReceivers(intent, 0) }
        return listOf(
            BydGateCheck("amapService", installed, AMAP_PACKAGE),
            BydGateCheck(
                "amapReceiver",
                if (receivers.isNotEmpty()) true else null,
                if (receivers.isEmpty()) "unresolved" else receivers.size.toString(),
            ),
        )
    }

    @Synchronized fun start(context: Context) {
        val selected = BydChannelSelection.evaluate(context)
        Log.i(
            "DiAuto-BYD",
            "start enabled=${Settings(context).bydNavigationEnabled} channels=$selected " +
                "cluster=${installed(context, AMAP_PACKAGE)} hud=${installed(context, SOMEIP_PACKAGE)}",
        )
        active = true
        if (initialized || selected.isEmpty()) return
        initialized = true
        val app = context.applicationContext
        if (selected.contains(BydChannelDiagnostics.GROUP_STANDALONE)) {
            var standalone: BydStandaloneHudOutput? = null
            schedule("diauto-standalone-navi", app, repeatNs = 1_000_000_000L) { value ->
                val output = standalone ?: BydStandaloneHudOutput.create(app)?.also { standalone = it }
                if (value == null) output?.clear()
                else output?.update(value.clusterIcon, value.roundaboutExit, value.distanceMeters, value.road)
            }
            return // This firmware has one validated windshield transport.
        }
        if (selected.contains(BydChannelDiagnostics.GROUP_AMAP)) {
            val cluster = BydClusterOutput(app)
            schedule("diauto-cluster", app, cluster::update)
        }
        if (selected.contains(BydChannelDiagnostics.GROUP_SOME_IP)) {
            var hudInitialized = false
            schedule("diauto-hud", app) { value ->
                if (value != null && !hudInitialized) {
                    BydHudBridge.initialize(app)
                    hudInitialized = true
                }
                if (hudInitialized) BydHudBridge.update(value)
            }
        }
    }

    @Synchronized internal fun currentForDiagnostic(context: Context): BydGuidance? =
        if (context.packageName.endsWith(".bydhudtest") && active && Settings(context).bydNavigationEnabled) latest.current() else null

    @Synchronized internal fun update(value: BydGuidance?) { if (active) latest.update(value) }
    @Synchronized fun stop() { active = false; latest.update(null) }

    private fun installed(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    private fun schedule(name: String, context: Context, send: (BydGuidance?) -> Unit) =
        schedule(name, context, 5_000_000_000L, send)

    private fun schedule(name: String, context: Context, repeatNs: Long, send: (BydGuidance?) -> Unit) {
        var previous: BydGuidance? = null
        var lastSendNs = 0L
        Executors.newSingleThreadScheduledExecutor { task -> Thread(task, name).apply { isDaemon = true } }
            .scheduleWithFixedDelay({
                try {
                    if (syntheticHold || BydStandaloneHudOutput.syntheticHold) return@scheduleWithFixedDelay
                    val value = if (active && Settings(context).bydNavigationEnabled) latest.current() else null
                    val now = System.nanoTime()
                    if (value != previous || now - lastSendNs >= repeatNs) {
                        send(value)
                        previous = value
                        lastSendNs = now
                    }
                } catch (error: Exception) { Log.w("DiAuto-BYD", "$name output failed", error) }
            }, 0, 500, TimeUnit.MILLISECONDS)
    }
}
