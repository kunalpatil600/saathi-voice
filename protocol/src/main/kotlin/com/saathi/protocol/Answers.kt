package com.saathi.protocol

/**
 * Short spoken answers, understood the same way by the phone (confirm card) and the backend (tasks).
 * Matching is on whole words of [normalizeSpeech] text, in Devanagari, Roman Hindi and English.
 */
object SpokenAnswers {

    private val YES = setOf(
        "haan", "han", "haa", "ha", "haanji", "hanji", "ji", "jee", "theek", "thik", "bhejo", "bhej",
        "yes", "ok", "okay", "sure", "send",
        "हाँ", "हां", "हा", "जी", "हांजी", "हाँजी", "ठीक", "भेजो", "भेज", "भेजिए", "ओके", "यस",
    )
    private val NO = setOf(
        "nahi", "nahin", "nai", "na", "naa", "mat", "no", "cancel", "mana",
        "नहीं", "नही", "ना", "मत", "नो", "कैंसल", "मना",
    )
    private val STOP = setOf(
        "ruko", "ruk", "rukiye", "roko", "rok", "band", "stop", "bas",
        "रुको", "रुक", "रुकिए", "रोको", "रोक", "बंद", "स्टॉप", "बस",
    )

    /**
     * true for a yes, false for a no, null when it is neither. Any "no" word wins ("mat bhejo",
     * "nahi karo"): saying no is always the safe reading.
     */
    fun yesOrNo(transcript: String): Boolean? {
        val words = words(transcript)
        return when {
            words.any { it in NO } -> false
            words.any { it in YES } -> true
            else -> null
        }
    }

    /**
     * A plain yes and nothing else ("haan", "haan ji", "haan bhej do", "theek hai"): the only spoken answer that
     * confirms a tap. A yes inside a longer sentence ("ji, pehle wala kholo") is not an answer to the card.
     */
    fun isPlainYes(transcript: String): Boolean {
        val words = words(transcript)
        return words.size in 1..3 && words.any { it in YES } && words.none { it in NO } && words.all { it in YES || it in YES_FILLERS }
    }

    private val YES_FILLERS = setOf(
        "do", "de", "dijiye", "karo", "kar", "maya", "please", "ab", "bilkul", "sahi", "hai", "hain",
        "दो", "दे", "दीजिए", "करो", "कर", "माया", "बिल्कुल", "सही", "है", "हैं",
    )

    /** "ruko", "band karo", "stop": the user wants the running task to stop. */
    fun isStop(transcript: String): Boolean = words(transcript).any { it in STOP }

    /**
     * A stop and nothing more ("ruko", "bas karo", "ruko yaar"), as opposed to a stop that goes on with a new
     * request ("ruko, dusra wala kholo"), which a screen task can take as a change of plan.
     */
    fun isOnlyStop(transcript: String): Boolean =
        isStop(transcript) && words(transcript).count { it !in STOP && it !in STOP_FILLERS } <= 1

    private val STOP_FILLERS = setOf(
        "karo", "kar", "do", "dijiye", "jao", "ab", "abhi", "please", "maya", "ji", "yaar", "bhai", "hey", "hai", "na",
        "it", "now", "that", "करो", "कर", "दो", "दीजिए", "जाओ", "अब", "अभी", "जी", "यार", "माया", "है",
    )

    private fun words(transcript: String) = normalizeSpeech(transcript).split(' ').filter { it.isNotEmpty() }
}
