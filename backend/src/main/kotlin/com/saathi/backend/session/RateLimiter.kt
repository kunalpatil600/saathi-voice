package com.saathi.backend.session

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/**
 * A token bucket per key (a user id): up to [capacity] at once, refilled evenly over [periodMs]. So
 * `RateLimiter(20, 60_000)` allows a burst of 20 and then one every 3 seconds. Kept in memory: limits reset
 * when the server restarts, which is fine for bursts (the daily budget will live in the database).
 */
class RateLimiter(
    private val capacity: Int,
    private val periodMs: Long,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private class Bucket(var tokens: Double, var at: Long)

    private val buckets = ConcurrentHashMap<String, Bucket>()

    /** Takes one for [key]; false when its bucket is empty (the caller must not do the costly thing). */
    fun tryAcquire(key: String): Boolean {
        if (capacity <= 0) return false
        val bucket = buckets.getOrPut(key) { Bucket(capacity.toDouble(), now()) }
        synchronized(bucket) {
            val t = now()
            bucket.tokens = min(capacity.toDouble(), bucket.tokens + (t - bucket.at) * capacity / periodMs.toDouble())
            bucket.at = t
            if (bucket.tokens < 1.0) return false
            bucket.tokens -= 1.0
            return true
        }
    }
}

/** What one user may spend in a short time. Daily budgets come later (see the review, issue 6, layer 1). */
data class SessionLimits(
    /** Utterances sent to speech-to-text per minute, per user (each one is a paid STT call). */
    val utterancesPerMinute: Int = 20,
    /** Claude screen tasks started per 10 minutes, per user. Rules and recipes are free and not counted. */
    val agentTasksPer10Minutes: Int = 10,
    /** Lines Maya speaks per minute, per user (each one is a paid text-to-speech call; short ones are cached). */
    val saysPerMinute: Int = 40,
)
