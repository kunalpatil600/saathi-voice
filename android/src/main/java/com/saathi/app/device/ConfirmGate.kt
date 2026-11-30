package com.saathi.app.device

import com.saathi.app.screen.Bounds

/**
 * One-time permissions for risky taps (send, call, delete, pay…), given only by the user on the phone.
 * The backend can't create a grant: it can only ask for the tap and get `needs_confirmation` back,
 * after which the phone asks the user.
 *
 * A grant covers one try at one button: the same app, the same words, the same place on screen, within
 * [VALID_MS]. The next tap takes it away whatever happens, so a yes given for "Send" in one chat can't be
 * used up later on another chat's "Send" (a stale retry used to leave it waiting).
 */
class ConfirmGate(private val now: () -> Long = System::currentTimeMillis) {

    class Grant internal constructor(
        private val packageName: String?,
        private val label: String,
        private val bounds: Bounds?,
        private val until: Long,
        private val now: () -> Long,
    ) {
        /** This grant is for the button [label] at [bounds] in [packageName], and still fresh. */
        fun covers(packageName: String?, label: String, bounds: Bounds?): Boolean =
            this.packageName == packageName && this.label == label && this.bounds == bounds && now() <= until
    }

    private var grant: Grant? = null

    /** The user said yes to tapping [label] at [bounds] in [packageName]. */
    @Synchronized
    fun allowOnce(packageName: String?, label: String, bounds: Bounds?) {
        grant = Grant(packageName, label, bounds, now() + VALID_MS, now)
    }

    /** Takes the grant away for the tap about to be tried: one yes is good for one try only. */
    @Synchronized
    fun take(): Grant? = grant.also { grant = null }

    /** Drops an unused grant (its tap was cancelled before it could take it). */
    @Synchronized
    fun clear() {
        grant = null
    }

    private companion object {
        const val VALID_MS = 30_000L
    }
}
