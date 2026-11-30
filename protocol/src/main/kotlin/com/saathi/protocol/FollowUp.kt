package com.saathi.protocol

/**
 * Words that point back at what Maya just did ("isko full screen karo", "dusra wala", "awaaz badhao").
 * Right after a task, such a request is a follow-up: it goes to the agent with the recent context,
 * not to the fixed rules, which would start something new (a fresh YouTube search).
 */
object FollowUp {

    private val WORDS = setOf(
        // this / that / it
        "ye", "yeh", "yah", "is", "isko", "ise", "iska", "iski", "iske", "isme", "ismein",
        "wo", "woh", "vo", "us", "usko", "use", "uska", "uski", "uske", "usme", "usmein", "this", "it", "that",
        "ये", "यह", "इस", "इसको", "इसे", "इसका", "इसकी", "इसके", "इसमें", "वो", "वह", "उस", "उसको", "उसे", "उसका", "उसकी", "उसके", "उसमें",
        // player and volume
        "fullscreen", "pause", "resume", "aage", "peeche", "piche", "agla", "agli", "agle", "next", "dusra", "doosra",
        "dusri", "doosri", "pichla", "pichli", "previous", "awaaz", "awaz", "aawaz", "volume", "tez", "dheere", "dhire",
        "wapas", "dobara", "replay",
        "फुल", "फ़ुल", "पॉज", "पॉज़", "आगे", "पीछे", "अगला", "अगली", "अगले", "दूसरा", "दूसरी", "दुसरा", "पिछला", "पिछली",
        "आवाज", "आवाज़", "वॉल्यूम", "तेज", "तेज़", "धीरे", "वापस", "दोबारा",
    )
    private val PHRASES = listOf("full screen", "फुल स्क्रीन", "फ़ुल स्क्रीन", "band karo", "बंद करो", "roko", "रोको", "phir se", "फिर से")

    /** True when [transcript] refers to what was just done. Only meaningful right after a task. */
    fun refersBack(transcript: String): Boolean {
        val text = normalizeSpeech(transcript)
        val words = text.split(' ').filter { it.isNotEmpty() }
        return words.any { it in WORDS } || PHRASES.any { " $it " in " $text " }
    }
}
