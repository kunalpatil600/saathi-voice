package com.saathi.backend.session

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RateLimiterTest {

    private var now = 0L
    private val limiter = RateLimiter(capacity = 3, periodMs = 60_000) { now }

    @Test
    fun aBurstUpToTheCapacityThenNothing() {
        repeat(3) { assertTrue(limiter.tryAcquire("kamla")) }
        assertFalse(limiter.tryAcquire("kamla"))
    }

    @Test
    fun itRefillsEvenlyOverThePeriod() {
        repeat(3) { limiter.tryAcquire("kamla") }
        now += 19_999
        assertFalse(limiter.tryAcquire("kamla"), "one comes back every 20 s")
        now += 1
        assertTrue(limiter.tryAcquire("kamla"))
        assertFalse(limiter.tryAcquire("kamla"))
        now += 10 * 60_000
        repeat(3) { assertTrue(limiter.tryAcquire("kamla")) }
        assertFalse(limiter.tryAcquire("kamla"), "never more than the capacity")
    }

    @Test
    fun eachUserHasTheirOwnBucket() {
        repeat(3) { limiter.tryAcquire("kamla") }
        assertTrue(limiter.tryAcquire("ramesh"))
    }

    @Test
    fun zeroMeansNever() {
        assertFalse(RateLimiter(0, 60_000) { now }.tryAcquire("kamla"))
    }
}
