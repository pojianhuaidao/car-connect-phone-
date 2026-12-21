package com.andrerinas.openheadunit.utils

import android.content.Context
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.icoca.IcocaProjectionActivity

/**
 * Whether the driver is looking at a projection right now, or would be the moment anything else on
 * this screen goes away.
 *
 * This is the question every "may I put my own screen on top?" decision has to ask, and it is spelled
 * with two signals because neither one alone is the truth:
 *
 *  - [IcocaProjectionActivity.isForeground] covers the case where the link phase has already fallen
 *    back to `Advertising` during an automatic reconnect but the mirror is still on screen — the page
 *    clears the flag in `onStop`, so this reads the actual visible state.
 *  - [com.andrerinas.openheadunit.connection.IcocaBridge.isSessionConnected] covers the mirror being
 *    merely *stopped* behind another screen with its session intact: raising something then still
 *    strands the projection, because nothing brings it back.
 *
 * `CommManager.isConnected` is deliberately not part of this and must not be used as a stand-in:
 * QPlay ships as an ICCOA-only build, so it reports false for an entire drive, and every guard built
 * on it silently never fires. That is exactly how the auto-start receivers ended up covering the
 * mirror twice over.
 *
 * Pairing is deliberately excluded — pairing is when the car *has* to come forward to show the PIN.
 */
object ProjectionVisibility {

    fun isOnScreen(context: Context): Boolean =
        IcocaProjectionActivity.isForeground || App.provide(context).icocaBridge.isSessionConnected
}
