package com.saathi.app.device

import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HoldTimerTest {

    private val hold = HoldTimer(1_200)

    @Test
    fun onlyAFullHoldConfirms() {
        hold.down(1_000)
        assertFalse(hold.done(1_000), "a touch is not a hold, even with animations off")
        assertFalse(hold.done(2_199))
        assertTrue(hold.done(2_200))
    }

    @Test
    fun lettingGoEarlyConfirmsNothing() {
        hold.down(0)
        hold.up()
        assertFalse(hold.done(5_000))
    }

    @Test
    fun aNewPressStartsTheTimeAgain() {
        hold.down(0)
        hold.up()
        hold.down(1_000)
        assertFalse(hold.done(1_500))
        assertTrue(hold.done(2_200))
    }
}
