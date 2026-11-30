package com.saathi.app.device

import com.saathi.app.screen.Bounds
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfirmGateTest {

    private var now = 0L
    private val gate = ConfirmGate { now }
    private val sendButton = Bounds(960, 2200, 1060, 2300)

    @Test
    fun aGrantCoversExactlyThatButtonOnce() {
        gate.allowOnce("com.whatsapp", "Send", sendButton)
        assertEquals(true, gate.take()?.covers("com.whatsapp", "Send", sendButton))
        assertNull(gate.take(), "one yes, one try")
    }

    @Test
    fun aGrantDoesNotCoverAnotherButtonAppOrPlace() {
        gate.allowOnce("com.whatsapp", "Send", sendButton)
        val grant = gate.take()!!
        assertFalse(grant.covers("com.whatsapp", "Delete", sendButton))
        assertFalse(grant.covers("com.google.android.gm", "Send", sendButton))
        // The same words somewhere else on screen (another chat's Send, a button that moved in).
        assertFalse(grant.covers("com.whatsapp", "Send", Bounds(960, 1200, 1060, 1300)))
    }

    @Test
    fun aGrantExpires() {
        gate.allowOnce("com.whatsapp", "Send", sendButton)
        now += 31_000
        assertFalse(gate.take()!!.covers("com.whatsapp", "Send", sendButton))
    }

    @Test
    fun aTryThatGoesNowhereStillUsesTheGrantUp() {
        // The retry came back stale: the yes must not wait for a later "Send" in another chat.
        gate.allowOnce("com.whatsapp", "Send", sendButton)
        gate.take()
        assertNull(gate.take())
    }

    @Test
    fun noGrantNoTap() {
        assertNull(gate.take())
        assertTrue(true)
    }
}
