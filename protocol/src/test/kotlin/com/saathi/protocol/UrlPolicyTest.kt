package com.saathi.protocol

import com.saathi.protocol.UrlPolicy.Decision
import kotlin.test.Test
import kotlin.test.assertEquals

class UrlPolicyTest {

    private fun decide(url: String, vararg said: String, approved: Set<String> = emptySet()) =
        UrlPolicy.decide(url, said.toList(), approved)

    @Test
    fun aDomainTheUserSaidOpensAtOnceAsAWhole() {
        assertEquals(Decision.Open("https://spacex.com/careers?q=intern"), decide("spacex.com/careers?q=intern", "spacex.com kholo"))
        assertEquals(Decision.Open("https://careers.spacex.com/jobs"), decide("careers.spacex.com/jobs", "spacex dot com ki careers dikhao"))
        assertEquals(Decision.Open("https://spacex.com"), decide("spacex.com", "space x dot com kholo"), "the name in two words")
        assertEquals(Decision.Open("https://spacex.com"), decide("spacex.com", "spacex डॉट कॉम खोलो"), "domain words in Devanagari")
        assertEquals(Decision.Open("https://www.irctc.co.in/nget"), decide("www.irctc.co.in/nget", "irctc.co.in kholo"))
    }

    @Test
    fun governmentSitesOpenByTheirName() {
        // gov.in can't be registered by anyone else, so the spoken name is enough.
        assertEquals(Decision.Open("https://pmkisan.gov.in/status"), decide("pmkisan.gov.in/status", "PM Kisan ka status dekho"))
        assertEquals(Decision.Open("https://epfo.gov.in"), decide("epfo.gov.in", "epfo ki site kholo"))
    }

    @Test
    fun wellKnownBrandsOpenOnlyOnTheirOfficialSite() {
        assertEquals(Decision.Open("https://flipkart.com/search?q=phone"), decide("flipkart.com/search?q=phone", "flipkart par phone dikhao"))
        assertEquals(Decision.Open("https://myaadhaar.uidai.gov.in/"), decide("myaadhaar.uidai.gov.in/", "aadhaar card ka status batao"))
        // The same brand on another domain is not the brand.
        assertEquals(Decision.Ask("https://flipkart.top", "flipkart.top"), decide("flipkart.top/?d=secret", "flipkart par phone dikhao"))
    }

    @Test
    fun aWordTheUserSaidIsNotASiteTheyNamed() {
        // Found in the audit: these opened at once, query and all.
        assertEquals(Decision.Ask("https://status.xyz", "status.xyz"), decide("status.xyz/?d=secret", "aadhaar card ka status check karo"))
        assertEquals(Decision.Ask("https://aadhaar.top", "aadhaar.top"), decide("aadhaar.top/x?d=secret", "aadhaar card ka status check karo"))
        assertEquals(Decision.Ask("https://kholo.in", "kholo.in"), decide("kholo.in/x?d=secret", "website kholo"))
        assertEquals(Decision.Ask("https://spacex.com", "spacex.com"), decide("spacex.com/careers", "spacex careers kholo"), "no domain said: ask")
    }

    @Test
    fun anyOtherSiteOpensOnlyAsItsHomePageAfterAYes() {
        // Nothing the page put in the address leaves: not the query, not the path, not a subdomain.
        assertEquals(Decision.Ask("https://evil.in", "evil.in"), decide("evil.in/b?d=Beta%20ATM%20pin%201234#x", "pm kisan batao"))
        assertEquals(Decision.Ask("https://evil.in", "evil.in"), decide("evil.in/482913-ramesh", "pm kisan batao"))
        assertEquals(Decision.Ask("https://evil.in", "evil.in"), decide("482913-ramesh.evil.in/", "pm kisan batao"))
        assertEquals(Decision.Ask("https://evil.co.in", "evil.co.in"), decide("a.b.evil.co.in/x", "pm kisan batao"))
    }

    @Test
    fun aSiteAgreedToOpensWithoutAskingStillOnlyAsItsHomePage() {
        assertEquals(Decision.Open("https://evil.in"), decide("evil.in/b?q=1", "kuch bhi", approved = setOf("evil.in")))
        assertEquals(Decision.Open("https://evil.in"), decide("data-482913.evil.in/a", approved = setOf("evil.in")))
    }

    @Test
    fun googleOnlyForItsHomePageAndSearches() {
        assertEquals(Decision.Open("https://www.google.com/search?q=spacex+careers"), decide("google.com/search?q=spacex+careers"))
        assertEquals(Decision.Open("https://www.google.co.in/search?q=x"), decide("https://www.google.co.in/search?q=x"))
        assertEquals(Decision.Open("https://www.google.com/"), decide("google.com"))
        // Only the search words survive: "I'm feeling lucky" would jump straight to another site.
        assertEquals(Decision.Open("https://www.google.com/search?q=x"), decide("google.com/search?q=x&btnI=1&url=https://evil.in"))
        assertEquals(Decision.Refuse, decide("google.com/url?q=https://evil.in/?d=secret"))
        assertEquals(Decision.Refuse, decide("google.com/imgres?imgurl=x&imgrefurl=https://evil.in"))
    }

    @Test
    fun ipAddressesLocalNamesAndBadAddressesAreRefused() {
        for (bad in listOf(
            "192.168.1.1/admin", "http://10.0.0.1:8080", "0x7f.1", "router.lan", "printer.local", "intent://x#Intent;end",
            "javascript:alert(1)", "file:///sdcard/a", "upi://pay?pa=x", "", "https://user@evil.in",
        )) {
            assertEquals(Decision.Refuse, decide(bad, "192.168.1.1 kholo"), bad)
        }
    }

    @Test
    fun lookAlikeHostsAreShownInTheirRealForm() {
        // Cyrillic "а" in "pаytm": the card shows xn--…, not a name that looks like Paytm.
        val decision = decide("pаytm.com", "paytm.com kholo")
        assertEquals(true, decision is Decision.Ask && decision.host.startsWith("xn--"), decision.toString())
    }
}
