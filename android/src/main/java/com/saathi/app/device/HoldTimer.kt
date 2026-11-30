package com.saathi.app.device

/**
 * Hold-to-confirm, timed by the clock: done only once the finger has stayed down for [holdMs]. Not by an
 * animation, which the system's "Remove animations" setting (common on low-end phones) ends at once, so a
 * brush of the finger would confirm.
 */
class HoldTimer(private val holdMs: Long) {
    private var downAt: Long? = null

    fun down(now: Long) { downAt = now }

    fun up() { downAt = null }

    /** The finger is still down and has been for [holdMs]. */
    fun done(now: Long): Boolean = downAt?.let { now - it >= holdMs } == true
}
