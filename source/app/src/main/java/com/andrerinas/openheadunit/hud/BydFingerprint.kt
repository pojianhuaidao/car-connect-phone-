package com.andrerinas.openheadunit.hud

/**
 * The one firmware this transport was physically verified on, and a readable diff against it.
 *
 * Pulled out of [BydStandaloneHudOutput] so the comparison can be unit tested without an Android
 * runtime: the companion of that class creates a [android.content.ComponentName] on load, which the
 * JVM test source set cannot do.
 */
internal object BydFingerprint {

    /** DiLink 5.1 / Android 13 build the windshield path was confirmed on. */
    const val EXPECTED = "BYD-AUTO/IVI/IVI:13/TP1A.220624.014/eng.build20260722.221155:user/release-keys"

    fun matches(actual: String): Boolean = actual == EXPECTED

    /**
     * Which segment differs, for the diagnostics screen.
     *
     * A report that only says "not equal" cannot tell a DiLink unit with an OTA'd incremental from a
     * completely different vendor. Fingerprints are
     * `brand/product/device:release/id/incremental:type/tags`, so naming the segment turns
     * "mismatch" into "segment 1 is not BYD".
     */
    fun diff(actual: String, expected: String = EXPECTED): String {
        val observed = actual.split('/')
        val wanted = expected.split('/')
        for (index in 0 until maxOf(observed.size, wanted.size)) {
            val left = observed.getOrNull(index) ?: return "segment ${index + 1} missing"
            val right = wanted.getOrNull(index) ?: return "segment ${index + 1} unexpected"
            if (left != right) return "segment ${index + 1} \"$left\" != \"$right\""
        }
        return "unknown"
    }
}
