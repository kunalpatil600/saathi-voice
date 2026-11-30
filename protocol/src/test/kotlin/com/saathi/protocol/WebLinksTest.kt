package com.saathi.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WebLinksTest {

    @Test
    fun plainAddressesBecomeHttps() {
        assertEquals("https://spacex.com", WebLinks.normalize("spacex.com"))
        assertEquals("https://www.spacex.com/careers", WebLinks.normalize(" www.spacex.com/careers "))
        assertEquals("https://spacex.com/careers?q=intern", WebLinks.normalize("https://spacex.com/careers?q=intern"))
        assertEquals("http://example.org:8080/a", WebLinks.normalize("http://example.org:8080/a"))
        assertEquals("https://example.org:8443", WebLinks.normalize("example.org:8443"))
    }

    @Test
    fun otherSchemesAreRefused() {
        for (bad in listOf("javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/a", "upi://pay?pa=x", "tel:123", "", "spacex", "https://")) {
            assertNull(WebLinks.normalize(bad), bad)
        }
    }

    @Test
    fun readPageAndOpenUrlTravel() {
        val request = ActionRequest("r1", ReadPage(), taskId = "t1")
        assertEquals(request, decodeServer(encodeServer(request)))
        val open = ActionRequest("r2", OpenUrl("https://spacex.com"))
        assertEquals(open, decodeServer(encodeServer(open)))
        val result = ActionResult("r1", ActionStatus.OK, text = "Starship Internship\nHawthorne, CA")
        assertEquals(result, decodeClient(encodeClient(result)))
    }
}
