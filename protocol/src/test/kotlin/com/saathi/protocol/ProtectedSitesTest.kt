package com.saathi.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtectedSitesTest {

    @Test
    fun banksWalletsAndBrokersOnTheWeb() {
        for (host in listOf(
            "onlinesbi.sbi", "retail.onlinesbi.sbi", "netbanking.hdfcbank.com", "www.icicibank.com", "paytm.com",
            "pay.google.com", "kite.zerodha.com", "netbanking.anybank.in", "xyzbank.co.in", "myupi.in", "secure.payu.in",
        )) {
            assertTrue(ProtectedSites.isProtected(host), host)
        }
    }

    @Test
    fun ordinarySitesAreNot() {
        for (host in listOf("youtube.com", "spacex.com", "google.com", "pmkisan.gov.in", "display.com", "groupie.com", null, "")) {
            assertFalse(ProtectedSites.isProtected(host), host.toString())
        }
    }

    @Test
    fun hostsFromTheAddressBar() {
        assertEquals("onlinesbi.sbi", ProtectedSites.hostFromAddressBar("onlinesbi.sbi/sbicollect/icollecthome.htm"))
        assertEquals("hdfcbank.com", ProtectedSites.hostFromAddressBar("https://www.hdfcbank.com"))
        assertNull(ProtectedSites.hostFromAddressBar("sbi net banking login"), "a search being typed")
        assertNull(ProtectedSites.hostFromAddressBar(null))
    }
}
