package com.saathi.app.screen

import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TapGuardTest {

    private fun node(cls: String, text: String? = null, b: Bounds, clickable: Boolean = false, covered: Boolean = false, uncovered: Bounds? = null, window: Int = 1) =
        UiNode(
            windowId = window, path = emptyList(), className = cls, text = text, contentDescription = null, hint = null,
            viewId = null, bounds = b, clickable = clickable, covered = covered, uncovered = uncovered,
        )

    /** A chat screen whose button [index] 2 is [button]; [extra] roots on top (a pop-up). */
    private fun screen(button: UiNode, vararg extra: UiNode, packages: Map<Int, String?> = emptyMap()) = TreeCompressor.compress(
        ScreenSnapshot(
            packageName = "com.whatsapp", displayWidth = 1080, displayHeight = 2400,
            roots = listOf(
                node(
                    "android.widget.FrameLayout", b = Bounds(0, 0, 1080, 2400),
                    children = listOf(node("android.widget.TextView", text = "Ramesh", b = Bounds(0, 100, 1080, 200)), button),
                ),
            ) + extra,
            windowPackages = packages,
        ),
        "o1",
    )

    private fun node(cls: String, b: Bounds, children: List<UiNode>) =
        UiNode(windowId = 1, path = emptyList(), className = cls, text = null, contentDescription = null, hint = null, viewId = null, bounds = b, children = children)

    private val attach = node("android.widget.ImageButton", text = "Attach", b = Bounds(900, 2200, 1060, 2300), clickable = true)

    @Test
    fun theSameScreenPasses() {
        assertTrue(TapGuard.stillSame(screen(attach), screen(attach), 2))
    }

    @Test
    fun aButtonThatMovedOrChangedFails() {
        val moved = attach.copy(bounds = Bounds(900, 2100, 1060, 2200))
        assertFalse(TapGuard.stillSame(screen(attach), screen(moved), 2), "moved: the finger would land elsewhere")
        // The same place now says "Install" (an ad slid in): the risk is different, so no tap.
        val relabelled = attach.copy(text = "Install")
        assertFalse(TapGuard.stillSame(screen(attach), screen(relabelled), 2))
    }

    @Test
    fun aPopUpOverTheButtonFails() {
        // Half the button is now under a dialog: the point the finger would touch is not the button's any more.
        val halfCovered = attach.copy(uncovered = Bounds(900, 2250, 1060, 2300))
        assertFalse(TapGuard.stillSame(screen(attach), screen(halfCovered), 2))
        // Fully covered: it is not even on the list, and index 2 is something else or nothing.
        assertFalse(TapGuard.stillSame(screen(attach), screen(attach.copy(covered = true)), 2))
    }

    @Test
    fun aMoneyWindowThatAppearsFails() {
        val wallet = node("android.widget.TextView", text = "Pay ₹500", b = Bounds(0, 1500, 1080, 1600)).copy(windowId = 2)
        val withWallet = screen(attach, wallet, packages = mapOf(1 to "com.whatsapp", 2 to "com.phonepe.app"))
        assertFalse(TapGuard.stillSame(screen(attach), withWallet, 2))
    }
}
