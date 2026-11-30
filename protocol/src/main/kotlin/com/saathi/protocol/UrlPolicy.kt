package com.saathi.protocol

import java.net.IDN

/**
 * Which web addresses Maya may open on her own. Text on a web page or in a message can try to get the model to
 * open an address that carries the user's data out (`evil.in/?d=<chat text>`, `evil.in/482913-ramesh`,
 * `482913.evil.in`). The phone enforces this policy (the backend checks it too), so a model that was talked into
 * it still can't do so:
 *
 * - **Never:** anything [WebLinks.normalize] rejects, IP addresses, local names (`localhost`, `router.lan`), and
 *   Google links other than its home page or a search (`google.com/url?q=…` forwards to any site).
 * - **At once, the whole address:** a site the user really named. That is: the user said its domain
 *   ("spacex.com", "spacex dot com"); or it is a government site (`gov.in`, `nic.in`…, which nobody else can
 *   register) whose name they said ("pm kisan" → `pmkisan.gov.in`); or it is the official site of a well-known
 *   brand they said ("flipkart" → `flipkart.com`, never `flipkart.top`). A Google search keeps only its words.
 * - **Anything else:** only after the user's yes, and then only the site's home page (`https://evil.in`): no
 *   path, query, fragment or subdomain, so even a yes given by habit lets nothing out. A site agreed to once in a
 *   task opens without asking again, still as its home page only.
 */
object UrlPolicy {

    sealed interface Decision {
        /** Open [url] now. */
        data class Open(val url: String) : Decision
        /** Ask the user first, showing [host] (the site's domain); on a yes, open [url] (its home page). */
        data class Ask(val url: String, val host: String) : Decision
        data object Refuse : Decision
    }

    private val SEARCH_SITES = setOf("google.com", "google.co.in")

    /** Second-level suffixes under which the site's own name is the third label from the end. */
    private val TWO_LEVEL_SUFFIXES = setOf(
        "co.in", "gov.in", "nic.in", "org.in", "net.in", "ac.in", "edu.in", "res.in", "mil.in", "firm.in", "gen.in",
        "ind.in", "co.uk", "org.uk", "ac.uk", "gov.uk", "com.au", "co.jp", "com.br", "co.za",
    )

    /** Suffixes only governments and institutions can register: naming the site is enough. */
    private val RESTRICTED_SUFFIXES = setOf("gov.in", "nic.in", "ac.in", "edu.in", "res.in", "mil.in", "gov", "mil", "edu")

    /** Official sites of brands people name without their domain ("flipkart par phone dikhao"). */
    private val BRAND_SITES: Map<String, Set<String>> = mapOf(
        "flipkart" to setOf("flipkart.com"), "फ्लिपकार्ट" to setOf("flipkart.com"),
        "amazon" to setOf("amazon.in", "amazon.com"), "अमेजन" to setOf("amazon.in"),
        "myntra" to setOf("myntra.com"), "meesho" to setOf("meesho.com"),
        "irctc" to setOf("irctc.co.in"), "आईआरसीटीसी" to setOf("irctc.co.in"),
        "naukri" to setOf("naukri.com"), "wikipedia" to setOf("wikipedia.org"),
        "youtube" to setOf("youtube.com"), "facebook" to setOf("facebook.com"), "instagram" to setOf("instagram.com"),
        "aadhaar" to setOf("uidai.gov.in"), "aadhar" to setOf("uidai.gov.in"), "आधार" to setOf("uidai.gov.in"),
        "passport" to setOf("passportindia.gov.in"), "पासपोर्ट" to setOf("passportindia.gov.in"),
    )

    /**
     * Domain words as speech-to-text may write them in Devanagari ("स्पेसएक्स डॉट कॉम"). Not "को" or "काम":
     * everyday words ("to", "work") that would turn "status काम karo" into `status.com`.
     */
    private val SPOKEN_DOMAIN_WORDS = mapOf(
        "डॉट" to "dot", "कॉम" to "com", "इन" to "in", "ओआरजी" to "org", "नेट" to "net", "गव" to "gov", "गोव" to "gov",
    )

    private val LOCAL_SUFFIXES = listOf(".localhost", ".local", ".internal", ".lan", ".home", ".arpa")

    /** Shortest government-site name that counts as said ("epfo", "cbse", "uidai"). */
    private const val MIN_NAME = 3

    /**
     * [spoken] is what the user said in this conversation (the phone's transcripts), [approvedHosts] the sites
     * (domains, as in [Decision.Ask.host]) the user said yes to in this task.
     */
    fun decide(raw: String, spoken: Collection<String>, approvedHosts: Set<String> = emptySet()): Decision {
        val url = WebLinks.normalize(raw) ?: return Decision.Refuse
        val host = hostOf(url) ?: return Decision.Refuse
        if (isIpAddress(host) || isLocal(host)) return Decision.Refuse
        val site = siteOf(host)
        if (site in SEARCH_SITES && host == site) return search(url, host)
        if (spoken.any { named(it, site) }) return Decision.Open(url)
        val home = "https://$site"
        return if (site in approvedHosts) Decision.Open(home) else Decision.Ask(home, site)
    }

    /**
     * The host of a [WebLinks.normalize]d URL: lowercased, without `www.`, port or trailing dot. Non-ASCII hosts
     * come back in their `xn--` form, so a look-alike name (Cyrillic "а" in "pаytm") shows up as what it is.
     */
    fun hostOf(url: String): String? {
        val authority = url.substringAfter("://").takeWhile { it != '/' && it != '?' && it != '#' }
        if ('@' in authority) return null
        val host = authority.substringBefore(':').trimEnd('.').lowercase().removePrefix("www.")
        if (host.isEmpty()) return null
        if (host.all { it.code < 128 }) return host
        return runCatching { IDN.toASCII(host, IDN.ALLOW_UNASSIGNED).lowercase() }.getOrNull()
    }

    /** The registrable domain: `careers.spacex.com` → `spacex.com`, `pmfby.gov.in` stays, `a.b.irctc.co.in` → `irctc.co.in`. */
    fun siteOf(host: String): String {
        val labels = host.split('.')
        val suffix = if (labels.size >= 3 && labels.takeLast(2).joinToString(".") in TWO_LEVEL_SUFFIXES) 2 else 1
        return labels.takeLast(suffix + 1).joinToString(".")
    }

    /** Google's home page, or a search with only its words (`btnI` and the like jump to another site). */
    private fun search(url: String, host: String): Decision {
        val rest = url.substringAfter("://").dropWhile { it != '/' && it != '?' && it != '#' }.substringBefore('#')
        val path = rest.substringBefore('?').ifEmpty { "/" }
        val words = rest.substringAfter('?', "").split('&').firstOrNull { it.startsWith("q=") }?.removePrefix("q=")
        return when {
            path == "/" && words == null -> Decision.Open("https://www.$host/")
            path == "/search" && !words.isNullOrEmpty() -> Decision.Open("https://www.$host/search?q=$words")
            else -> Decision.Refuse
        }
    }

    /** Dotted numbers or hex (`192.168.1.1`, `0x7f.1`): no real top-level domain is numeric. */
    private fun isIpAddress(host: String): Boolean {
        val tld = host.substringAfterLast('.')
        return tld.all(Char::isDigit) || tld.startsWith("0x")
    }

    private fun isLocal(host: String): Boolean = host == "localhost" || LOCAL_SUFFIXES.any { host.endsWith(it) }

    /** What the user said, as plain lowercase words, domain words in Latin ("डॉट कॉम" → "dot com"). */
    private fun words(transcript: String): List<String> =
        normalizeSpeech(transcript).split(' ').filter { it.isNotEmpty() }
            .map { SPOKEN_DOMAIN_WORDS[it] ?: it }
            .map { w -> w.filter(Char::isLetterOrDigit) }
            .filter { it.isNotEmpty() }

    /** The user named [site] (a registrable domain) in [transcript]: see the class description. */
    private fun named(transcript: String, site: String): Boolean {
        val said = words(transcript)
        val labels = site.split('.')
        val name = labels.first().filter(Char::isLetterOrDigit)
        val suffix = labels.drop(1)
        if (BRAND_SITES.any { (brand, sites) -> site in sites && normalizeSpeech(brand) in said }) return true
        if (suffix.joinToString(".") in RESTRICTED_SUFFIXES && name.length >= MIN_NAME && saysName(said, name) != null) return true
        // The domain itself: the name (one word, or two said apart: "space x") then its suffix, "dot"s skipped.
        val withoutDots = said.filter { it != "dot" }
        var from = 0
        while (true) {
            val end = saysName(withoutDots, name, from) ?: return false
            if (withoutDots.drop(end).take(suffix.size) == suffix) return true
            from = end
        }
    }

    /** Where [name] ends in [said] (said as one word, or as two words together), searching from [from]; else null. */
    private fun saysName(said: List<String>, name: String, from: Int = 0): Int? {
        for (i in from until said.size) {
            if (said[i] == name) return i + 1
            if (i + 1 < said.size && said[i] + said[i + 1] == name) return i + 2
        }
        return null
    }
}
