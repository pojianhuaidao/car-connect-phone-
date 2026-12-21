package com.andrerinas.openheadunit.hud

import android.content.pm.ResolveInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * Regression for the alps 8227L_demo (fake Android 8 Go / real API 23) launch crash:
 * PackageManager.queryBroadcastReceivers returned null, `runCatching {}.getOrDefault(emptyList())`
 * let the null through, and `receivers.isNotEmpty()` threw in MainActivity.onCreate.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(application = android.app.Application::class, sdk = [33], manifest = Config.NONE)
class BydNavigationOutputsTest {

    @Test
    fun `a null receiver list collapses to empty`() {
        assertTrue(resolveReceivers { null }.isEmpty())
    }

    @Test
    fun `a throwing query collapses to empty`() {
        assertTrue(resolveReceivers { throw RuntimeException("ROM PackageManager broke") }.isEmpty())
    }

    @Test
    fun `a real receiver list survives`() {
        val one = ResolveInfo()
        assertEquals(listOf(one), resolveReceivers { listOf(one) })
    }
}
