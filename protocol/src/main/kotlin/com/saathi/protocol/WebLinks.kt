package com.saathi.protocol

/** Web addresses Maya may open. Both sides use it: the backend before asking, the phone before opening. */
object WebLinks {
    private val scheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val host = Regex("^[\\p{L}0-9-]+(\\.[\\p{L}0-9-]+)+(:[0-9]{1,5})?([/?#].*)?$")

    /**
     * [raw] as an https/http URL ("spacex.com/careers" → "https://spacex.com/careers"), or null when it is
     * not a plain web address: other schemes (intent:, file:, javascript:, upi:, tel:…) are never opened.
     */
    fun normalize(raw: String): String? {
        val url = raw.trim().replace(" ", "")
        if (url.isEmpty()) return null
        val lower = url.lowercase()
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            val rest = url.substringAfter("://")
            return if (host.matches(rest)) url else null
        }
        if (scheme.containsMatchIn(url) && !Regex("^[^/]+:[0-9]").containsMatchIn(url)) return null
        return if (host.matches(url)) "https://$url" else null
    }
}
