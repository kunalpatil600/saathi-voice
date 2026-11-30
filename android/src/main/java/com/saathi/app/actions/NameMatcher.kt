package com.saathi.app.actions

/**
 * Matches a spoken name against saved names across scripts: "रमेश" finds "Ramesh Kumar", "मम्मी"
 * finds "Mummy", "व्हाट्सऐप" finds "WhatsApp". Both sides are reduced to a consonant skeleton
 * (Devanagari transliterated, vowels and 'h' dropped, look-alike sounds merged, repeats collapsed).
 * Deliberately simple; good enough to pick from a phone's contacts or installed apps.
 */
object NameMatcher {

    /** Best match for [spoken] among [candidates], or null. Higher-quality matches win; ties keep list order. */
    fun <T> best(spoken: String, candidates: List<T>, nameOf: (T) -> String): T? {
        val target = skeleton(spoken)
        if (target.isEmpty()) return null
        var bestScore = 0
        var bestItem: T? = null
        for (candidate in candidates) {
            val score = score(target, nameOf(candidate))
            if (score > bestScore) {
                bestScore = score
                bestItem = candidate
            }
        }
        return bestItem
    }

    /** 3 = whole name matches, 2 = one word of it matches, 1 = a word starts with it; 0 = no match. */
    fun score(spokenSkeleton: String, candidateName: String): Int {
        val whole = skeleton(candidateName)
        if (whole.isEmpty()) return 0
        if (whole == spokenSkeleton) return 3
        val words = candidateName.split(Regex("[\\s._-]+")).map(::skeleton).filter { it.isNotEmpty() }
        if (words.any { it == spokenSkeleton }) return 2
        if (spokenSkeleton.length >= 3 && words.any { it.startsWith(spokenSkeleton) }) return 1
        return 0
    }

    fun skeleton(name: String): String {
        val latin = transliterate(name.lowercase())
        val merged = latin
            .replace(Regex("y(?=[^a-z]|$)"), "i") // word-final y sounds like ee: "Mummy" = "मम्मी"
            .replace("ph", "f").replace("w", "v").replace("z", "j").replace("q", "k")
            .replace("ck", "k").replace("c", "k")
            .filter { it in 'a'..'z' }
            .filter { it !in "aeiouh" }
        return buildString { for (ch in merged) if (isEmpty() || last() != ch) append(ch) }
    }

    private fun transliterate(text: String): String = buildString {
        for (ch in text) append(DEVANAGARI[ch] ?: ch.toString())
    }

    private val DEVANAGARI: Map<Char, String> = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "n",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "n",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "f", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v", 'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
        'ळ' to "l", // letters with a nukta (क़, ज़, फ़ …) arrive as letter + nukta; the nukta maps to ""
        'अ' to "a", 'आ' to "a", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u", 'ऋ' to "ri",
        'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o", 'ॲ' to "e",
        'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u", 'ृ' to "ri",
        'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ॉ' to "o", 'ॅ' to "e",
        'ं' to "n", 'ँ' to "n", 'ः' to "h", '्' to "", '़' to "",
    )
}
