package com.saathi.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SafetyTest {

    @Test
    fun moneyAppsAreProtected() {
        assertTrue(ProtectedApps.isProtected("com.phonepe.app"))
        assertTrue(ProtectedApps.isProtected("net.one97.paytm"))
        assertTrue(ProtectedApps.isProtected("com.sbi.lotusintouch"))
        // Not listed, caught by name or package
        assertTrue(ProtectedApps.isProtected("com.example.xyz", "Punjab National Bank ONE"))
        assertTrue(ProtectedApps.isProtected("com.example.xyz", "Amazon Pay"))
        assertTrue(ProtectedApps.isProtected("com.example.xyz", "PayZapp"))
        assertTrue(ProtectedApps.isProtected("in.example.mybank.retail", null))
        assertTrue(ProtectedApps.isProtected("com.example", "बैंक ऑफ़ इंडिया"))
    }

    @Test
    fun ordinaryAppsAreNot() {
        assertFalse(ProtectedApps.isProtected("com.whatsapp", "WhatsApp"))
        assertFalse(ProtectedApps.isProtected("com.google.android.youtube", "YouTube"))
        assertFalse(ProtectedApps.isProtected("com.android.vending", "Play Store"))
        assertFalse(ProtectedApps.isProtected("com.android.settings", "Display settings"))
        assertFalse(ProtectedApps.isProtected("com.spotify.music", "Spotify"))
    }

    @Test
    fun secretsAreSensitive() {
        assertTrue(SensitiveFields.isSensitive(isPassword = true))
        assertTrue(SensitiveFields.isSensitive(false, "Enter OTP"))
        assertTrue(SensitiveFields.isSensitive(false, null, "com.bank:id/mpin_input"))
        assertTrue(SensitiveFields.isSensitive(false, "UPI PIN"))
        assertTrue(SensitiveFields.isSensitive(false, "ओटीपी डालें"))
        assertTrue(SensitiveFields.isSensitive(false, "6-digit verification code"))
        assertFalse(SensitiveFields.isSensitive(false, "Message"))
        assertFalse(SensitiveFields.isSensitive(false, "Search contacts"))
        assertFalse(SensitiveFields.isSensitive(false, "Spinner shopping"), "pin only as a word")
    }

    @Test
    fun buttonsThatChangeThePhoneOrCostMoneyNeedTheHoldButton() {
        for (label in listOf("Install", "Allow", "Allow all the time", "Turn on", "इंस्टॉल करें", "Pay ₹500", "Delete", "Join group")) {
            assertTrue(RiskyActions.needsHold(label), label)
            assertEquals(TapRisk.Level.HOLD, TapRisk.of("com.android.vending", label), label)
        }
        for (label in listOf("Send", "Voice call", "Share")) {
            assertFalse(RiskyActions.needsHold(label), label)
            assertEquals(TapRisk.Level.ASK, TapRisk.of("com.whatsapp", label), label)
        }
        assertEquals(TapRisk.Level.NONE, TapRisk.of("com.whatsapp", "Chats"))
    }

    @Test
    fun screensThatDecideAboutThePhoneAskForEveryTapThatMatters() {
        // Permission dialogs and the installer: every tap, whatever it says.
        assertEquals(TapRisk.Level.HOLD, TapRisk.of("com.google.android.permissioncontroller", "Only this time"))
        assertEquals(TapRisk.Level.HOLD, TapRisk.of("com.android.packageinstaller", "Done"))
        // Settings: switches (accessibility, unknown apps) ask; finding a page ("Display") does not.
        assertEquals(TapRisk.Level.HOLD, TapRisk.of("com.android.settings", "Use Saathi", toggles = true))
        assertEquals(TapRisk.Level.HOLD, TapRisk.of("com.samsung.android.settings", "Install unknown apps", toggles = true))
        assertEquals(TapRisk.Level.NONE, TapRisk.of("com.android.settings", "Display"))
        assertEquals(TapRisk.Level.NONE, TapRisk.of("com.whatsapp", "Mute notifications", toggles = true))
    }

    @Test
    fun riskyButtonsNeedConfirmation() {
        for (label in listOf("Send", "भेजें", "Voice call", "Delete", "Pay ₹500", "Place order", "Log out", "हटाएं")) {
            assertTrue(RiskyActions.needsConfirmation(label), label)
        }
        for (label in listOf("Search", "Back", "Calls", "Chats", "Settings", "Display", "Clear search", null)) {
            assertFalse(RiskyActions.needsConfirmation(label), label.toString())
        }
    }

    @Test
    fun screenRendersAsNumberedList() {
        val screen = ScreenState(
            observationId = "o1", packageName = "com.whatsapp", appLabel = "WhatsApp", width = 1080, height = 2400,
            keyboardOpen = true, elements = listOf(
                ScreenElement(1, "ImageButton", "Back", clickable = true, x = 50, y = 120),
                ScreenElement(2, "EditText", "Message", clickable = true, editable = true, x = 500, y = 2200),
                ScreenElement(3, "ImageButton", "Send", clickable = true, x = 1000, y = 2200),
            ),
        )
        assertEquals(
            """
            app: WhatsApp (com.whatsapp) | screen 1080x2400 | keyboard open
            [1] ImageButton "Back" clickable
            [2] EditText "Message" clickable editable
            [3] ImageButton "Send" clickable
            """.trimIndent(),
            screen.render(),
        )
    }

    @Test
    fun screenActionsRoundTrip() {
        val screen = ScreenState("o1", "com.whatsapp", null, 1080, 2400, elements = listOf(ScreenElement(1, "Button", "OK", x = 1, y = 2)))
        val messages = listOf(
            ActionRequest("r1", ReadScreen),
            ActionRequest("r2", TapElement("o1", 3)),
            ActionRequest("r3", TypeText("o1", 2, "नमस्ते")),
            ActionRequest("r4", ScrollScreen(ScrollDirection.DOWN)),
            ActionRequest("r5", PressKey(SystemKey.BACK)),
        )
        for (m in messages) assertEquals(m, decodeServer(encodeServer(m)))
        val result = ActionResult("r1", ActionStatus.OK, screen = screen)
        assertEquals(result, decodeClient(encodeClient(result)))
    }
}
