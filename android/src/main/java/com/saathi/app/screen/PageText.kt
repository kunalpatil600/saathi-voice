package com.saathi.app.screen

import com.saathi.protocol.SecretCodes

/**
 * Collects a page's text across several reads (a web page in one go, a list that loads as it scrolls in
 * several), top to bottom, each line once. Lines longer than one read can't be split, so the cap is soft
 * by at most one line.
 */
class PageText(private val maxChars: Int) {
    private val seen = HashSet<String>()
    private val lines = ArrayList<String>()
    private var chars = 0

    val full: Boolean get() = chars >= maxChars

    /** Adds the lines of one read; returns how many were new. */
    fun add(read: List<String>): Int {
        var added = 0
        for (raw in read) {
            if (full) break
            val line = clean(raw) ?: continue
            if (!seen.add(line)) continue
            lines += line
            chars += line.length + 1
            added++
        }
        return added
    }

    fun text(): String = lines.joinToString("\n").let { if (it.length > maxChars) it.take(maxChars) + "…" else it }

    private fun clean(raw: String): String? {
        // One-time codes (an SMS, a login page) never leave the phone.
        val line = SecretCodes.mask(raw.replace(WHITESPACE, " ").trim())
        return line.takeIf { it.length >= MIN_LINE && it.any(Char::isLetterOrDigit) }
    }

    private companion object {
        val WHITESPACE = Regex("\\s+")
        const val MIN_LINE = 2
    }
}
