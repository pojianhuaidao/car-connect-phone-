package com.andrerinas.openheadunit.hud

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.andrerinas.openheadunit.BuildConfig
import java.security.MessageDigest
import java.util.Locale

/** Ordinary-app IPC to the real stock receiver. No shell, local socket or permission grant. */
internal class BydStandaloneHudOutput private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("byd_standalone_hud", Context.MODE_PRIVATE)
    private val session = BydStandaloneSession(
        send = { packet ->
            app.sendBroadcast(Intent("byd.hud.NAVIGATION").setComponent(TARGET)
                .putExtra("normal", packet).addFlags(Intent.FLAG_RECEIVER_FOREGROUND))
            Log.d(TAG, "dispatch uid=${Process.myUid()} bytes=${packet.split(',').size}")
        },
        rememberPendingClear = { pending ->
            check(prefs.edit().putBoolean("pending_clear", pending).commit()) { "Cannot persist HUD cleanup" }
        },
        needsRecovery = prefs.getBoolean("pending_clear", false),
    )

    init {
        Log.i(TAG, "Standalone navigation ready uid=${Process.myUid()} helper=none")
        // Retain the journal if dispatch fails; the next scheduled tick retries.
        runCatching { session.clear() }.onFailure { Log.w(TAG, "Startup clear will retry", it) }
    }

    fun update(icon: Int, exit: Int, distanceMeters: Int, road: String) =
        session.update(icon, exit, distanceMeters, road)
    fun clear() = session.clear()

    companion object {
        private const val TAG = "BYD-Standalone-Live"
        private val TARGET = ComponentName("com.byd.clusterdebug", "com.byd.clusterdebug.BroadcastReceiverCAN")
        private const val EXPECTED_VERSION = 10601004L
        private const val EXPECTED_SIGNATURE =
            "efe3ca8ada0d10c655c3df9910ad2ebc121a47d9a6358434eb24074309933efc"

        /**
         * Release identities allowed through the gate, injected from `app/build.gradle.kts`.
         *
         * Kept out of this file on purpose: the list used to be a literal here, so changing
         * `applicationId` for the fork left the gate testing upstream package names and Channel A
         * could never pass on this build. The build now also fails when the two drift apart.
         * Debug variants are absent by design — they are never installed in a car.
         */
        private val ALLOWED_PACKAGES: Set<String> =
            BuildConfig.BYD_HUD_ALLOWED_PACKAGES.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

        /** Probe results are reused this long so the settings list cannot hammer PackageManager. */
        private const val PROBE_TTL_MS = 1_500L

        private var probeAtMs = 0L

        /** Null means "no cached probe", which is also how [invalidateProbe] marks it dirty. */
        private var probeValue: BydProbe? = null

        @Volatile var syntheticHold = false

        fun create(context: Context): BydStandaloneHudOutput? =
            if (available(context)) BydStandaloneHudOutput(context) else null

        /** Enable production and diagnostic packages only on the physically tested firmware. */
        fun available(context: Context): Boolean = probeCached(context).ok

        /**
         * [probe] behind a short TTL. The settings screen re-reads availability on every list
         * rebuild and the diagnostics screen probes again; both must agree, and both must not cost
         * eleven binder round-trips each time.
         */
        internal fun probeCached(context: Context): BydProbe = synchronized(this) {
            val cached = probeValue
            if (cached != null && SystemClock.elapsedRealtime() - probeAtMs < PROBE_TTL_MS) return cached
            return probe(context).also { probeValue = it; probeAtMs = SystemClock.elapsedRealtime() }
        }

        /**
         * Forces the next [probeCached] call to re-read, for the diagnostics screen's refresh.
         *
         * Clearing the value rather than zeroing a timestamp on purpose: `now - 0 < TTL` is true
         * while the device has been up for less than [PROBE_TTL_MS], which would have made this a
         * no-op exactly during the boot window this app can auto-start in.
         */
        internal fun invalidateProbe() = synchronized(this) { probeValue = null }

        /**
         * Every condition [available] enforces, together with the value actually observed, split into
         * the environment checks and Channel A's own. The diagnostics screen renders this same probe,
         * so it can never describe a rule other than the one being enforced, and it reports every
         * failure at once instead of only the first.
         */
        internal fun probe(context: Context): BydProbe {
            val manager = context.packageManager
            // GET_SIGNING_CERTIFICATES, signingInfo and longVersionCode all arrived in API 28. The
            // gate used to dodge them by returning early; probing everything means guarding instead.
            val info = runCatching {
                manager.getPackageInfo(
                    TARGET.packageName,
                    if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0,
                )
            }.getOrNull()
            val signers = if (Build.VERSION.SDK_INT >= 28) info?.signingInfo?.apkContentsSigners else null
            val versionCode = if (Build.VERSION.SDK_INT >= 28) info?.longVersionCode else null
            val signature = digest(signers)
            val receiver = runCatching { manager.getReceiverInfo(TARGET, 0) }.getOrNull()
            val application = info?.applicationInfo
            val isSystemApp = application != null && application.flags and ApplicationInfo.FLAG_SYSTEM != 0
            val fingerprintOk = BydFingerprint.matches(Build.FINGERPRINT)
            val environment = listOf(
                BydGateCheck("sdk", Build.VERSION.SDK_INT >= 28, Build.VERSION.SDK_INT.toString()),
                BydGateCheck("package", context.packageName in ALLOWED_PACKAGES, context.packageName),
                // Reported, not enforced: a rotated signing key must never silently close a channel
                // the owner cannot diagnose. This line is how "is this the release build?" is answered.
                BydGateCheck("appSignature", null, signatureOf(manager, context.packageName) ?: "unknown"),
                BydGateCheck(
                    "fingerprint",
                    fingerprintOk,
                    if (fingerprintOk) Build.FINGERPRINT
                    else "${Build.FINGERPRINT} (differs at ${BydFingerprint.diff(Build.FINGERPRINT)})",
                ),
                BydGateCheck("fingerprintExpected", null, BydFingerprint.EXPECTED),
            )
            val channel = listOf(
                BydGateCheck("clusterDebugInstalled", info != null, TARGET.packageName),
                BydGateCheck(
                    "clusterDebugVersion",
                    versionCode == EXPECTED_VERSION,
                    versionCode?.toString() ?: "unknown",
                ),
                BydGateCheck("clusterDebugSystem", isSystemApp, isSystemApp.toString()),
                BydGateCheck("clusterDebugSignature", signature == EXPECTED_SIGNATURE, signature ?: "unknown"),
                BydGateCheck("receiverEnabled", receiver != null && receiver.enabled, receiver?.enabled?.toString() ?: "not found"),
                BydGateCheck("receiverExported", receiver != null && receiver.exported, receiver?.exported?.toString() ?: "not found"),
                BydGateCheck(
                    "receiverPermission",
                    receiver != null && receiver.permission.isNullOrEmpty(),
                    receiver?.permission?.ifEmpty { "declared, empty" } ?: "not found",
                ),
            )
            return BydProbe(environment = environment, receiver = channel)
        }

        /** SHA-256 of the single signing certificate, or null when unavailable or re-signed. */
        private fun signatureOf(manager: PackageManager, packageName: String): String? {
            if (Build.VERSION.SDK_INT < 28) return null
            val info = runCatching {
                manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }.getOrNull() ?: return null
            return digest(info.signingInfo?.apkContentsSigners)
        }

        private fun digest(signers: Array<Signature>?): String? =
            signers?.takeIf { it.size == 1 }?.first()?.let { signer ->
                MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
                    .joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 255) }
            }
    }
}
