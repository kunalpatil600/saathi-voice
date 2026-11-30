package com.saathi.backend.brain

import com.saathi.protocol.CallContact
import com.saathi.protocol.KnownApps
import com.saathi.protocol.Navigate
import com.saathi.protocol.OpenApp
import com.saathi.protocol.WhatsAppMessage
import com.saathi.protocol.YouTubeSearch
import com.saathi.protocol.normalizeSpeech

/**
 * Maya's rules: fixed patterns for the everyday commands, in Hindi (Devanagari), Hinglish (Roman) and
 * English. Free and instant; requests they don't know go to the Claude screen agent when it is set up.
 *
 * Understands: open an app, call someone, navigate somewhere, play/search on YouTube, write a
 * WhatsApp message, and a few questions about Maya. Anything else gets a polite "I can't do that yet".
 * Replies are Hindi, in Maya's voice (feminine first person, polite आप).
 */
class RuleBasedBrain(
    /**
     * The Claude screen agent is configured. Then a request that only starts with an app ("chrome mein spacex ki
     * website kholo") goes to it whole; without it, opening that app is the best the rules can do.
     */
    private val agentAvailable: Boolean = false,
) : MayaBrain {

    override suspend fun reply(transcript: String, language: String?): BrainReply {
        val text = stripFillers(normalizeSpeech(transcript))
        return whatsApp(text) ?: call(text) ?: youTube(text) ?: navigate(text) ?: openApp(text) ?: smallTalk(text)
            ?: say(FALLBACK, "fallback")
    }

    private fun whatsApp(text: String): BrainReply? {
        if (KnownApps.find(text)?.key != "whatsapp") return null
        val wa = alt(WHATSAPP)
        val on = "(?: (?:par|pe|पर|पे))?"
        val patterns = listOf(
            // "whatsapp par ramesh ko main aa raha hoon bhejo"
            Regex("^$wa$on (.+?) (?:ko|को) (.+?) ${alt(SEND)}$"),
            // "ramesh ko whatsapp par likho ki main aa raha hoon" / "ramesh ko whatsapp par main aa raha hoon bhejo"
            Regex("^(.+?) (?:ko|को) $wa$on ${alt(SEND)} (.+)$"),
            Regex("^(.+?) (?:ko|को) $wa$on (.+?) ${alt(SEND)}$"),
        )
        for (pattern in patterns) {
            val match = pattern.find(text) ?: continue
            val name = display(match.groupValues[1])
            val message = cleanMessage(match.groupValues[2])
            if (name.isEmpty() || message.isEmpty()) continue
            return BrainReply(
                text = "$name के लिए संदेश लिख रही हूँ। भेजने से पहले आपसे पूछूँगी।",
                language = HINDI,
                action = WhatsAppMessage(name, message),
                intent = "whatsapp_message",
            )
        }
        // "ramesh ko whatsapp karo": open the chat with nothing typed
        Regex("^(.+?) (?:ko|को) $wa(?: ${alt(DO)})?$").find(text)?.let { match ->
            val name = display(match.groupValues[1])
            return BrainReply("$name की व्हाट्सऐप चैट खोल रही हूँ।", HINDI, WhatsAppMessage(name, ""), "whatsapp_chat")
        }
        return null
    }

    private fun call(text: String): BrainReply? {
        val name = Regex("^(.+?) (?:ko|को) ${alt(CALL)}$").find(text)?.groupValues?.get(1)
            ?: Regex("^(?:call|कॉल|dial) (.+)$").find(text)?.groupValues?.get(1)?.removeSuffix(" ko")?.removeSuffix(" को")
            ?: return null
        if (name.isBlank() || name.trim() in DO || KnownApps.find(name) != null) return null
        val contact = display(name)
        return BrainReply(
            text = "$contact का नंबर लगा दिया है। फ़ोन करने के लिए हरा बटन दबाइए।",
            language = HINDI,
            action = CallContact(contact),
            intent = "call_contact",
        )
    }

    private fun youTube(text: String): BrainReply? {
        val yt = alt(YOUTUBE)
        val play = alt(PLAY)
        val open = "(?:kholo|khol do|open karo|kholkar|khol ke|खोलो|खोल दो|ओपन करो|खोलकर|खोल के)"
        val raw = Regex("^$yt (?:par|pe|पर|पे) (.+?) $play$").find(text)?.groupValues?.get(1)
            ?: Regex("^(.+?) $yt (?:par|pe|पर|पे) $play$").find(text)?.groupValues?.get(1)
            // "youtube kholo aur comedy video chalao"
            ?: Regex("^$yt $open(?: (?:aur|and|और))? (.+?) $play$").find(text)?.groupValues?.get(1)
            ?: Regex("^play (.+?)(?: on youtube)?$").find(text)?.groupValues?.get(1)
            // "comedy video chalao", "bhajan lagao": a song or video, said without YouTube
            ?: Regex("^(.+?) $play$").find(text)?.groupValues?.get(1)?.takeIf { q -> (SONG + VIDEO).any { " $it " in " $q " } }
            ?: return null
        val query = searchWords(raw)
        // "ye video chalao", "video chalao": no search words; the video on screen is meant.
        if (query.split(' ').all { it in VIDEO || it in THIS }) return null
        return BrainReply("यूट्यूब पर \"$query\" ढूँढ रही हूँ।", HINDI, YouTubeSearch(query), "youtube_search")
    }

    /** "koi comedy video search karke" → "comedy video": how the request was said is not what to search for. */
    private fun searchWords(raw: String): String {
        var q = " $raw "
        for (tail in SEARCH_TAILS) q = q.replace(Regex(" ${Regex.escape(tail)} "), " ")
        val words = q.trim().split(' ').filter { it.isNotEmpty() }
        return words.dropWhile { it in ANY }.joinToString(" ").ifEmpty { raw }
    }

    private fun navigate(text: String): BrainReply? {
        val place = Regex("^(.+?) (?:ka|ki|ke|का|की|के) (?:rasta|raasta|रास्ता)(?: ${alt(SHOW)})?$").find(text)?.groupValues?.get(1)
            ?: Regex("^(.+?) ${alt(GO)}$").find(text)?.groupValues?.get(1)
            ?: Regex("^(?:navigate to|directions to|take me to|way to) (.+)$").find(text)?.groupValues?.get(1)
            ?: return null
        val destination = display(place.removeSuffix(" tak").removeSuffix(" तक"))
        if (destination.isBlank()) return null
        return BrainReply("$destination का रास्ता खोल रही हूँ।", HINDI, Navigate(destination), "navigate")
    }

    /**
     * "X kholo" opens app X only when X is an app's name: a known app ("व्हाट्सऐप", "camera chalu karo"), or a short
     * unknown name with an open verb ("flipkart kholo"). Anything else is not an app: "spacex ki website kholo",
     * "modi ka bhashan chalao", "torch chalu karo" fall through, so the screen agent does them.
     */
    private fun openApp(text: String): BrainReply? {
        val verbed = Regex("^(.+?) (${alt(OPEN)})$").find(text)
        val openWord = verbed?.groupValues?.get(2)?.let { it in OPEN_ONLY } ?: true // "open X", or just "whatsapp"
        val spoken = verbed?.groupValues?.get(1)
            ?: Regex("^(?:open|ओपन|launch) (.+)$").find(text)?.groupValues?.get(1)
            ?: text.takeIf { KnownApps.find(it)?.aliases?.map(::normalizeSpeech)?.contains(it) == true } // just "whatsapp"
            ?: return null
        val words = spoken.split(' ').filter { it.isNotEmpty() && it !in APP_WORDS }
        val known = KnownApps.find(spoken)
        if (known != null) {
            // "whatsapp", "mera whatsapp app": just the app. "chrome mein spacex ki website": a job in the app.
            val aliasWords = known.aliases.flatMap { normalizeSpeech(it).split(' ') }.toSet()
            val justTheApp = words.all { it in aliasWords }
            if (!justTheApp && agentAvailable) return null
        } else {
            val looksLikeAName = openWord && words.size in 1..MAX_APP_NAME_WORDS && words.none { it in NOT_AN_APP }
            if (!looksLikeAName) return null
        }
        val name = known?.hindiName ?: display(words.joinToString(" "))
        if (name.isBlank()) return null
        return BrainReply(
            text = "ठीक है, $name खोल रही हूँ।",
            language = HINDI,
            action = OpenApp(appName = name, appKey = known?.key),
            intent = "open_app",
        )
    }

    private fun smallTalk(text: String): BrainReply? {
        fun has(words: List<String>) = words.any { " $it " in " $text " }
        return when {
            has(WHO) -> say(WHO_REPLY, "who_are_you")
            has(ABILITIES) -> say(ABILITIES_REPLY, "what_can_you_do")
            has(HOW_ARE_YOU) -> say("मैं ठीक हूँ, धन्यवाद! बताइए, मैं क्या करूँ?", "how_are_you")
            has(THANKS) -> say("आपका स्वागत है। कुछ और करना हो तो बताइए।", "thanks")
            text.isEmpty() || text.split(" ").all { it in GREETINGS } -> say("नमस्ते! बताइए, मैं क्या करूँ?", "greeting")
            else -> null
        }
    }

    /** "ramesh kumar" → "Ramesh Kumar"; Devanagari is unchanged. */
    private fun display(raw: String): String =
        raw.trim().split(" ").filter { it.isNotEmpty() }.joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }

    private fun say(text: String, intent: String) = BrainReply(text, HINDI, null, intent)

    /** Drops wake words and politeness words that carry no meaning for the rules. */
    private fun stripFillers(text: String): String =
        text.split(" ").filter { it.isNotEmpty() && it !in FILLERS }.joinToString(" ")

    /** "ki main aa raha hoon" → "main aa raha hoon"; drops a trailing "message". */
    private fun cleanMessage(raw: String): String =
        raw.trim()
            .removePrefix("ki ").removePrefix("कि ").removePrefix("ke ")
            .removeSuffix(" message").removeSuffix(" मैसेज").removeSuffix(" संदेश")
            .trim()

    private fun alt(words: List<String>) = words.sortedByDescending { it.length }.joinToString("|", "(?:", ")") { Regex.escape(it) }

    private companion object {
        const val HINDI = "hi-IN"

        val FILLERS = setOf(
            "hey", "हे", "hi", "maya", "माया", "please", "plz", "pls", "zara", "jara", "जरा", "ji", "जी",
            "mera", "meri", "mere", "मेरा", "मेरी", "मेरे", "mujhe", "मुझे", "hamein", "हमें", "aap", "आप", "tum", "तुम", "abhi", "अभी",
        )
        val OPEN = listOf(
            "kholo", "khol do", "khol dijiye", "kholiye", "khol", "kholna", "open karo", "open", "start karo",
            "chalu karo", "shuru karo", "chalao", "chala do", "launch karo",
            "खोलो", "खोल दो", "खोल दीजिए", "खोलिए", "खोलिये", "खोल", "खोलना", "ओपन करो", "ओपन", "चालू करो",
            "शुरू करो", "चलाओ", "चला दो",
        )
        /** Verbs that only ever mean "open" (not "chalao"/"chalu karo", which also mean play or switch on). */
        val OPEN_ONLY = setOf(
            "kholo", "khol do", "khol dijiye", "kholiye", "khol", "kholna", "open karo", "open", "launch karo",
            "खोलो", "खोल दो", "खोल दीजिए", "खोलिए", "खोलिये", "खोल", "खोलना", "ओपन करो", "ओपन",
        )
        /** Said around an app's name, not part of it: "mera flipkart app kholo". */
        val APP_WORDS = setOf("app", "apps", "application", "ऐप", "एप", "एप्प", "एप्लीकेशन")
        /** Words that show the request is about something other than an app (a site, a video, part of a sentence). */
        val NOT_AN_APP = setOf(
            "website", "site", "webpage", "page", "link", "video", "videos", "gaana", "gana", "song", "bhajan", "bhashan",
            "news", "khabar", "ka", "ki", "ke", "mein", "me", "par", "pe", "se", "wala", "wali", "wale", "aur",
            "वेबसाइट", "साइट", "पेज", "लिंक", "वीडियो", "गाना", "भजन", "भाषण", "खबर", "ख़बर", "का", "की", "के", "में",
            "पर", "पे", "से", "वाला", "वाली", "वाले", "और",
        )
        /** Unknown app names are short ("flipkart", "jio tv", "dream 11"); longer is a sentence, not a name. */
        const val MAX_APP_NAME_WORDS = 3

        val CALL = listOf(
            "call karo", "call kar do", "call lagao", "call kijiye", "call karna", "call", "phone karo", "phone lagao",
            "phone kar do", "phone milao", "phone lagaiye", "dial karo",
            "कॉल करो", "कॉल कर दो", "कॉल लगाओ", "कॉल कीजिए", "कॉल", "फोन करो", "फोन लगाओ", "फोन कर दो",
            "फोन मिलाओ", "फोन लगाइए", "फोन लगा दो",
        )
        val YOUTUBE = listOf("youtube", "you tube", "यूट्यूब", "यू ट्यूब")
        val PLAY = listOf(
            "chalao", "chala do", "lagao", "laga do", "dikhao", "sunao", "bajao", "play karo", "search karo", "dhundo",
            "चलाओ", "चला दो", "लगाओ", "लगा दो", "दिखाओ", "सुनाओ", "बजाओ", "प्ले करो", "सर्च करो", "ढूंढो", "ढूँढो",
        )
        val VIDEO = listOf("video", "videos", "वीडियो", "वीडियोज़", "वीडियोज")
        val THIS = listOf("ye", "yeh", "ya", "wo", "woh", "vo", "is", "us", "koi", "ek", "ये", "यह", "वो", "वह", "इस", "उस", "कोई", "एक", "ko", "को")
        /** Words that say how to search, not what. Longest first: "search karo aur" before "search karo". */
        val SEARCH_TAILS = listOf(
            "search karke", "search kar ke", "search karo aur", "search kar", "search karo", "dhundh kar", "dhund kar",
            "dhoondh kar", "dhundh ke", "dhund ke", "dhoondh ke", "dhundho aur", "dhundo aur",
            "सर्च करके", "सर्च कर के", "सर्च करो और", "सर्च कर", "सर्च करो", "ढूंढ कर", "ढूँढ कर", "ढूंढ के", "ढूँढ के", "ढूंढो और",
        ).map(::normalizeSpeech).sortedByDescending { it.length }
        /** "koi comedy video", "ek accha bhajan": the first words don't name a video. */
        val ANY = listOf("koi", "koi bhi", "ek", "accha", "achha", "acha", "badhiya", "कोई", "एक", "अच्छा", "बढ़िया", "bhi", "भी").map(::normalizeSpeech).toSet()
        val SONG = listOf("gaana", "gana", "gaane", "gane", "song", "songs", "bhajan", "गाना", "गाने", "भजन", "गीत", "aarti", "आरती")
        val SHOW = listOf("dikhao", "batao", "dikhaiye", "bataiye", "दिखाओ", "बताओ", "दिखाइए", "बताइए", "dikha do", "दिखा दो")
        val GO = listOf("jana hai", "jaana hai", "le chalo", "जाना है", "ले चलो", "pahuncha do", "पहुँचा दो", "पहुंचा दो")
        val WHATSAPP = listOf("whatsapp", "whats app", "व्हाट्सऐप", "व्हाट्सएप", "वॉट्सऐप", "वॉट्सएप", "व्हाट्सअप", "वाट्सएप", "व्हाट्सप")
        val SEND = listOf(
            "bhejo", "bhej do", "likho", "likh do", "bolo", "bol do", "message karo", "message bhejo", "bhejiye", "likhiye",
            "भेजो", "भेज दो", "लिखो", "लिख दो", "बोलो", "बोल दो", "मैसेज करो", "मैसेज भेजो", "संदेश भेजो", "भेजिए", "लिखिए",
        )
        val DO = listOf("karo", "kar do", "करो", "कर दो", "kijiye", "कीजिए")
        val WHO = listOf("kaun ho", "कौन हो", "who are you", "your name", "tumhara naam", "तुम्हारा नाम", "aapka naam", "आपका नाम", "कौन है")
        val ABILITIES = listOf("kya kar sakti", "क्या कर सकती", "what can you do", "kya kya kar", "क्या क्या कर", "क्या-क्या कर")
        val HOW_ARE_YOU = listOf("kaisi ho", "कैसी हो", "how are you", "कैसी हैं", "kaise ho", "कैसे हो")
        val THANKS = listOf("dhanyavad", "dhanyawad", "धन्यवाद", "shukriya", "शुक्रिया", "thank you", "thanks", "थैंक यू", "थैंक्स")
        val GREETINGS = setOf("namaste", "namaskar", "नमस्ते", "नमस्कार", "hello", "हेलो", "हैलो", "pranam", "प्रणाम", "राम", "ram")

        const val WHO_REPLY = "मैं माया हूँ, आपकी साथी। आप मुझसे ऐप खोलने, फ़ोन लगाने, रास्ता दिखाने या गाना चलाने को कह सकते हैं।"
        const val ABILITIES_REPLY = "मैं ऐप खोल सकती हूँ, फ़ोन लगा सकती हूँ, रास्ता दिखा सकती हूँ, यूट्यूब पर गाना चला सकती हूँ और व्हाट्सऐप पर संदेश लिख सकती हूँ। बस बोलिए।"
        const val FALLBACK = "माफ़ कीजिए, ये मैं अभी नहीं कर पाती। आप कह सकते हैं: \"व्हाट्सऐप खोलो\" या \"यूट्यूब पर भजन चलाओ\"।"
    }
}
