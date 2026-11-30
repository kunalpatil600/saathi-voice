package com.saathi.app.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTextTest {

    @Test
    fun keepsOrderAndDropsRepeatsAcrossScrolls() {
        val page = PageText(maxChars = 1_000)
        assertEquals(3, page.add(listOf("Starship Intern", "Hawthorne,\n  CA", "Apply")))
        // After a scroll, part of the old screen is still visible.
        assertEquals(2, page.add(listOf("Apply", "Responsibilities", "  ", "•", "Build test stands")))
        assertEquals(0, page.add(listOf("Responsibilities", "Build test stands")))
        assertEquals("Starship Intern\nHawthorne, CA\nApply\nResponsibilities\nBuild test stands", page.text())
    }

    @Test
    fun stopsAtTheCap() {
        val page = PageText(maxChars = 20)
        page.add(listOf("aaaaaaaaaa", "bbbbbbbbbb", "cccccccccc"))
        assertTrue(page.full)
        assertTrue(page.text().length <= 21)
    }

    @Test
    fun codesInThePageTextAreHidden() {
        val page = PageText(maxChars = 1_000)
        page.add(listOf("Your login OTP is 774411", "Order 123456 shipped"))
        assertEquals("Your login OTP is [code hidden]\nOrder 123456 shipped", page.text())
    }
}
