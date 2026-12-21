package com.andrerinas.openheadunit.aap

/**
 * Whether an auto-start event may bring the app's own screens forward, or must stay a background
 * "wake the service" event.
 *
 * Two sources go through here — the Bluetooth auto-start receiver and the Wi-Fi one, plus
 * `AapService`'s immediate Wi-Fi check on startup. They share the cooldown on purpose: the point is
 * "no more than one screen per minute walked in front of the driver", not "one per minute each", and
 * the Bluetooth path re-arms the service, which re-runs the Wi-Fi check, so two independent windows
 * would let them fire in sequence.
 *
 * Auto-start exists so a phone that connects over the air lands the user in the session instead of on
 * a launcher they have to dig through. That assumes one connect per drive. On a real head unit the
 * link flaps and `ACTION_ACL_CONNECTED` for *the same already-paired phone* arrives in bursts —
 * twenty-five of them in DiAuto-report-20261021, seven followed 17–60 ms later by an
 * `ICCOA projection: onPause` that nothing else accounts for, the densest eight inside 56.8 s and the
 * closest two 620 ms apart. The service's own purpose is served by the first event, so every later
 * one is a duplicate as far as the driver is concerned, yet each also raised `MainActivity`.
 *
 * Raising the activity is not a no-op. Home screen and mirror are single instances in **separate
 * tasks** (see `taskAffinity` in the manifest), so bringing `MainActivity` forward covers the mirror
 * without touching it: the driver watching a projection lands on the standby screen mid-scene, and if
 * they were in some other head-unit app entirely, QPlay walks in front of that. `MainActivity` then
 * re-checks the Android Auto path only — which never reports connected in an ICCOA-only build — so
 * nothing pulls the mirror back and the standby screen is where they stay. The relaunch goes through
 * `onNewIntent`, which used to log nothing at all, which is why these jumps read as "the app moved on
 * its own".
 *
 * Suppression is about *the same phone flapping*, not about rate-limiting a person: ACL reconnects
 * arrive sub-second apart, while nobody re-pairs a phone inside a minute.
 *
 * [decide] is pure and unit-tested; [evaluate] owns the shared stamp and is what callers use.
 */
object AutoStartUiPolicy {

    /**
     * How long one auto-start is allowed to have brought the UI forward for.
     *
     * Sized against the measured flap rather than guessed: the densest minute in
     * DiAuto-report-20261021 carries **eight** connect events for the same already-paired phone
     * inside 56.8 s. A window that covers the whole burst collapses it into a single screen raise.
     * Losing the auto-open for a minute is the cheap half of the trade — the driver can tap the
     * icon — while a screen walking in front of the mirror is the complaint this exists for.
     *
     * It is also cheaper than it looks: this gates only the *standby screen* launch. The mirror still
     * opens by itself the moment the phone brings the link up (`MainActivity.observeIcocaState`),
     * which is the outcome auto-start was really after, and the service is woken on every event
     * regardless.
     */
    const val UI_LAUNCH_COOLDOWN_MS = 60_000L

    /** Why this event does not get to show anything. */
    enum class Suppression {
        /** A projection is on screen, or would be covered while its session is still running. */
        PROJECTION_ON_SCREEN,

        /** Another auto-start already raised the UI moments ago; this is the same flap, not a new one. */
        COOLDOWN,
    }

    data class Result(
        val launch: Boolean,
        /** Set only when [launch] is false, for the log. */
        val suppressed: Suppression? = null,
        /** Stamp to remember as the last UI launch; null means "keep the previous one". */
        val launchedAt: Long? = null,
    )

    /**
     * Process-wide, because the framework builds a fresh receiver instance per broadcast: an instance
     * field would restart the window on every event and a flap burst would sail straight through it.
     */
    @Volatile
    private var sharedLastLaunchAt: Long? = null

    /**
     * @param projectionOnScreen from [com.andrerinas.openheadunit.utils.ProjectionVisibility] — the
     *        mirror is visible **or** its session is running.
     * @param lastLaunchAt when auto-start last raised the UI, or null if it never did.
     */
    fun decide(
        projectionOnScreen: Boolean,
        now: Long,
        lastLaunchAt: Long?,
        cooldownMs: Long = UI_LAUNCH_COOLDOWN_MS,
    ): Result {
        if (projectionOnScreen) {
            return Result(launch = false, suppressed = Suppression.PROJECTION_ON_SCREEN)
        }
        lastLaunchAt?.let {
            // Negative deltas fall through to "launch" on purpose: elapsedRealtime does not run
            // backwards, and a stamp that somehow sits in the future must not read as "just now".
            val since = now - it
            if (since in 0 until cooldownMs) {
                return Result(launch = false, suppressed = Suppression.COOLDOWN)
            }
        }
        return Result(launch = true, launchedAt = now)
    }

    /** [decide] against the shared stamp, consuming it when a launch is granted. */
    @Synchronized
    fun evaluate(projectionOnScreen: Boolean, now: Long): Result =
        decide(projectionOnScreen, now, sharedLastLaunchAt).also { if (it.launch) sharedLastLaunchAt = now }

    /** Test seam: the stamp is process-wide state, and tests must not inherit each other's order. */
    internal fun resetForTests() {
        sharedLastLaunchAt = null
    }
}
