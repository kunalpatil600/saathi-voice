package com.saathi.backend.brain

import com.saathi.backend.memory.ShortMemory
import com.saathi.backend.task.KeepScrolling
import com.saathi.backend.task.Recipe
import com.saathi.backend.task.SendHere
import com.saathi.backend.task.TypeHere
import com.saathi.backend.task.WhatsAppSend
import com.saathi.backend.task.YouTubePlay
import com.saathi.protocol.CallContact
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.KnownApps
import com.saathi.protocol.MediaCommand
import com.saathi.protocol.MediaControl
import com.saathi.protocol.OpenApp
import com.saathi.protocol.PressKey
import com.saathi.protocol.ScrollDirection
import com.saathi.protocol.ScrollScreen
import com.saathi.protocol.SystemKey
import com.saathi.protocol.WhatsAppMessage
import com.saathi.protocol.YouTubeSearch
import com.saathi.protocol.normalizeSpeech

/** What a quick command does: a single action, a recipe, or only a reply (e.g. "whom?"). */
sealed interface Quick {
    val reply: String
    /** Short name for logs (never the user's words). */
    val intent: String

    data class Act(override val reply: String, override val intent: String, val action: DeviceAction) : Quick
    data class Run(override val reply: String, override val intent: String, val recipe: Recipe) : Quick
    data class Say(override val reply: String, override val intent: String) : Quick
}

/**
 * Everyday one-step commands, handled at once and for free, before the rules and before Claude:
 *
 * | Said | Does |
 * |---|---|
 * | "neeche scroll karo", "upar karo", "scroll down" | scrolls the main list (never taps a tab) |
 * | "scroll karte raho", "youtube par lagatar scroll karo" | scrolls every few seconds until "ruko" ([KeepScrolling]) |
 * | "video roko", "pause karo", "gaana band karo" | pauses what is playing |
 * | "video chalu karo", "play karo", "resume karo" | resumes |
 * | "agla video", "next karo" / "pichla gaana" | next / previous |
 * | "awaaz badhao" / "awaaz kam karo" | music volume up / down |
 * | "aage karo" / "peeche karo" (video) | forward / rewind |
 * | "wapas jao", "back karo" / "home jao" | Back / Home |
 * | "'main aa raha hoon' likho", "likho …" | types into the field on screen ([TypeHere]) |
 * | "bhej do", "send karo" | taps Send in the open app, after the user's yes ([SendHere]) |
 * | "usko call karo", "unko message karo", "usko … bhejo" | the contact from the last request |
 * | "wahi gaana phir lagao", "woh video dobara chalao" | the last YouTube search again |
 * | "wahi app kholo", "wapas kholo" | the last app |
 */
object QuickCommands {

    fun match(transcript: String, facts: ShortMemory.Facts): Quick? {
        val text = strip(normalizeSpeech(transcript))
        if (text.isEmpty()) return null
        return keepScrolling(text) ?: scroll(text) ?: media(text) ?: keys(text) ?: remembered(text, facts) ?: send(text) ?: type(text)
    }

    /** "scroll karte raho", "lagatar scroll karo", "youtube shorts mein infinite scroll karo". */
    private fun keepScrolling(text: String): Quick? {
        val scroll = "(?:scroll|स्क्रॉल)"
        val down = "(?:(?:${alt(DOWN)}) )?"
        val match = Regex("^(?:(.+?) )?(?:${alt(NON_STOP)}) $down$scroll(?: (?:${alt(DO)}))?$").find(text)
            ?: Regex("^(?:(.+?) )?$down$scroll (?:${alt(KEEP_DOING)})$").find(text)
            ?: return null
        // "youtube (par|mein)", "reels", "instagram ki reels": open a named app first; other words name the feed.
        val where = match.groupValues[1]
        val app = where.takeIf { it.isNotEmpty() }?.let(KnownApps::find)
        return Quick.Run(
            "ठीक है, स्क्रॉल करती रहूँगी। रोकना हो तो \"रुको\" बोलिए।",
            "keep_scrolling",
            KeepScrolling(app?.let { OpenApp(appName = it.hindiName, appKey = it.key) }),
        )
    }

    private fun scroll(text: String): Quick? {
        val down = alt(DOWN)
        val up = alt(UP)
        val verb = alt(SCROLL_VERB)
        val where = "(?:(?:screen|page|list|स्क्रीन|पेज) (?:ko |को )?)?"
        Regex("^$where(?:$down)(?: (?:ki taraf|की तरफ))?(?: (?:scroll|स्क्रॉल))? (?:$verb)$|^(?:scroll|स्क्रॉल) (?:$down)(?: (?:$verb))?$")
            .find(text)?.let { return Quick.Act("नीचे कर रही हूँ।", "scroll_down", ScrollScreen(ScrollDirection.DOWN)) }
        Regex("^$where(?:$up)(?: (?:ki taraf|की तरफ))?(?: (?:scroll|स्क्रॉल))? (?:$verb)$|^(?:scroll|स्क्रॉल) (?:$up)(?: (?:$verb))?$")
            .find(text)?.let { return Quick.Act("ऊपर कर रही हूँ।", "scroll_up", ScrollScreen(ScrollDirection.UP)) }
        return null
    }

    private fun media(text: String): Quick? {
        val m = "(?:${alt(MEDIA_WORDS)})"
        val subject = "(?:$m(?: (?:ko|को))? )?"
        val play = "(?:${alt(PLAY_VERB)})"
        val amount = "(?:(?:${alt(A_BIT)}) )?"
        fun act(reply: String, intent: String, command: MediaCommand) = Quick.Act(reply, intent, MediaControl(command))
        fun hit(pattern: String) = Regex(pattern).matches(text)
        return when {
            hit("^$subject(?:${alt(PAUSE)})$") || hit("^$m(?: (?:ko|को))? (?:band karo|band kar do|बंद करो|बंद कर दो)$") ->
                act("रोक दिया।", "media_pause", MediaCommand.PAUSE)
            hit("^$subject(?:${alt(RESUME)})$") -> act("चला दिया।", "media_play", MediaCommand.PLAY)
            hit("^(?:${alt(NEXT)})(?: $m)?(?: $play)?$") -> act("अगला चला रही हूँ।", "media_next", MediaCommand.NEXT)
            hit("^(?:${alt(PREVIOUS)})(?: $m)?(?: $play)?$") -> act("पिछला चला रही हूँ।", "media_previous", MediaCommand.PREVIOUS)
            hit("^(?:${alt(VOLUME)}) $amount(?:${alt(LOUDER)})$") -> act("आवाज़ बढ़ा दी।", "volume_up", MediaCommand.VOLUME_UP)
            hit("^(?:${alt(VOLUME)}) $amount(?:${alt(QUIETER)})$") -> act("आवाज़ कम कर दी।", "volume_down", MediaCommand.VOLUME_DOWN)
            hit("^$subject(?:aage|आगे) (?:karo|kar do|badhao|करो|कर दो|बढ़ाओ|बढाओ)$") -> act("आगे कर दिया।", "media_forward", MediaCommand.FORWARD)
            hit("^$subject(?:peeche|piche|पीछे) (?:karo|kar do|करो|कर दो)$") -> act("पीछे कर दिया।", "media_rewind", MediaCommand.REWIND)
            else -> null
        }
    }

    private fun keys(text: String): Quick? {
        if (Regex("^(?:wapas|vapas|वापस|peeche|piche|पीछे|back|बैक) (?:jao|chalo|aao|jaiye|karo|जाओ|चलो|आओ|जाइए|करो)$").matches(text) || text == "back") {
            return Quick.Act("वापस जा रही हूँ।", "back", PressKey(SystemKey.BACK))
        }
        if (Regex("^(?:home|होम)(?: (?:screen|स्क्रीन))?(?: (?:par|pe|पर|पे))? (?:jao|chalo|le jao|jaiye|जाओ|चलो|ले जाओ|जाइए)$").matches(text)) {
            return Quick.Act("होम पर जा रही हूँ।", "home", PressKey(SystemKey.HOME))
        }
        return null
    }

    private fun remembered(text: String, facts: ShortMemory.Facts): Quick? {
        val them = alt(THEM)
        val again = "(?:(?:phir se|fir se|dobara|फिर से|दोबारा) )?"
        if (Regex("^(?:$them) $again(?:call|phone|फोन|कॉल) (?:karo|kar do|lagao|milao|करो|कर दो|लगाओ|मिलाओ)$").matches(text)) {
            val contact = facts.contact ?: return Quick.Say(WHOM, "call_who")
            return Quick.Act("$contact का नंबर लगा दिया है। फ़ोन करने के लिए हरा बटन दबाइए।", "call_remembered", CallContact(contact))
        }
        Regex("^(?:$them) (?:(?:whatsapp|व्हाट्सऐप|व्हाट्सएप) (?:par |pe |पर |पे )?)?(.+?) (?:bhejo|bhej do|likho|likh do|भेजो|भेज दो|लिखो|लिख दो)$")
            .find(text)?.let { m ->
                val contact = facts.contact ?: return Quick.Say(WHOM, "message_who")
                val message = m.groupValues[1].removePrefix("ki ").removePrefix("कि ").trim()
                if (message.isNotEmpty() && message !in MESSAGE_WORDS) {
                    return Quick.Run("$contact के लिए संदेश लिख रही हूँ। भेजने से पहले आपसे पूछूँगी।", "message_remembered", WhatsAppSend(WhatsAppMessage(contact, message)))
                }
            }
        if (Regex("^(?:$them) (?:(?:whatsapp|व्हाट्सऐप|व्हाट्सएप|message|मैसेज) )(?:karo|kar do|करो|कर दो)$").matches(text)) {
            val contact = facts.contact ?: return Quick.Say(WHOM, "chat_who")
            return Quick.Act("$contact की व्हाट्सऐप चैट खोल रही हूँ।", "chat_remembered", WhatsAppMessage(contact, ""))
        }
        val same = "(?:wahi|vahi|wo|woh|vo|वही|वो)"
        val againNow = "(?:phir se|fir se|dobara|फिर से|दोबारा)"
        val m = "(?:${alt(MEDIA_WORDS)})"
        val play = "(?:${alt(PLAY_VERB)})"
        // "wahi gaana (phir se) lagao", "phir se wahi video chalao", "gaana dobara lagao"
        if (Regex("^$same (?:$againNow )?$m (?:$againNow )?$play$|^$againNow (?:$same )?$m $play$|^$m $againNow $play$").matches(text)) {
            val media = facts.media ?: return null // nothing remembered: the rules treat it as a new search
            return Quick.Run("\"$media\" फिर से चला रही हूँ।", "media_again", YouTubePlay(YouTubeSearch(media)))
        }
        if (Regex("^(?:$same app|वही ऐप|(?:wapas|vapas|वापस|phir se|fir se|dobara|फिर से|दोबारा)) (?:kholo|khol do|open karo|खोलो|खोल दो)$").matches(text)) {
            val app = facts.appName ?: return Quick.Say("कौन सा ऐप खोलूँ? नाम बताइए।", "app_which")
            return Quick.Act("$app फिर से खोल रही हूँ।", "app_again", OpenApp(app, appKey = facts.appKey))
        }
        return null
    }

    private fun send(text: String): Quick? =
        if (text in SEND) Quick.Run("भेजने से पहले आपसे पूछूँगी।", "send_here", SendHere()) else null

    private fun type(text: String): Quick? {
        // "Ramesh ko WhatsApp par … likho" is the WhatsApp rule's, not this.
        if (KnownApps.find(text) != null || Regex(" (?:ko|को) ").containsMatchIn(" $text ")) return null
        val verb = alt(TYPE_VERB)
        val words = Regex("^(?:(?:yahan|yaha|isme|ismein|यहाँ|यहां|इसमें) )?(?:(?:$verb) )(?:ki |कि )?(.+)$").find(text)?.groupValues?.get(1)
            ?: Regex("^(?:(?:yahan|yaha|isme|ismein|यहाँ|यहां|इसमें) )?(.+?) (?:$verb)$").find(text)?.groupValues?.get(1)
            ?: return null
        val message = words.removePrefix("ki ").removePrefix("कि ").trim()
        if (message.isEmpty() || message in MESSAGE_WORDS) return null
        return Quick.Run("लिख रही हूँ।", "type_here", TypeHere(message))
    }

    private fun strip(text: String) = text.split(' ').filter { it.isNotEmpty() && it !in FILLERS }.joinToString(" ")

    private fun alt(words: List<String>) =
        words.map(::normalizeSpeech).distinct().sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }

    private const val WHOM = "किसको? नाम बताइए।"

    private val FILLERS = setOf(
        "hey", "हे", "maya", "माया", "please", "plz", "zara", "jara", "जरा", "ji", "जी",
        "abhi", "अभी", "jaldi", "जल्दी",
    ).map(::normalizeSpeech).toSet()
    private val NON_STOP = listOf(
        "lagatar", "lagaatar", "lagataar", "laga taar", "continuous", "continuously", "infinite", "non stop", "nonstop",
        "baar baar", "bar bar", "automatic", "auto", "लगातार", "बार बार", "नॉन स्टॉप", "ऑटोमैटिक", "इनफिनिट",
    )
    private val KEEP_DOING = listOf(
        "karte raho", "karti raho", "karte rehna", "karti rehna", "karte rahiye", "karti rahiye", "karte jao", "karti jao",
        "करते रहो", "करती रहो", "करते रहना", "करती रहना", "करते रहिए", "करती रहिए", "करते जाओ", "करती जाओ",
    )
    private val DO = listOf("karo", "kar do", "kijiye", "kar dijiye", "करो", "कर दो", "कीजिए", "कर दीजिए")
    private val DOWN = listOf("neeche", "niche", "nichhe", "नीचे", "down", "डाउन")
    private val UP = listOf("upar", "uppar", "ऊपर", "उपर", "up", "अप")
    private val SCROLL_VERB = listOf(
        "karo", "kar do", "kijiye", "jao", "chalo", "le jao", "le chalo", "scroll karo", "scroll kar do", "kar dijiye",
        "करो", "कर दो", "कीजिए", "जाओ", "चलो", "ले जाओ", "ले चलो", "स्क्रॉल करो", "स्क्रॉल कर दो", "कर दीजिए",
    )
    private val MEDIA_WORDS = listOf(
        "video", "gaana", "gana", "gaane", "song", "music", "bhajan", "youtube", "reel", "वीडियो", "गाना", "गाने", "भजन",
        "म्यूजिक", "म्यूज़िक", "यूट्यूब", "रील",
    )
    private val PAUSE = listOf("roko", "rok do", "rokiye", "pause karo", "pause kar do", "pause", "रोको", "रोक दो", "रोकिए", "पॉज करो", "पॉज़ करो", "पॉज कर दो")
    private val RESUME = listOf(
        "chalu karo", "chalu kar do", "play karo", "play kar do", "resume karo", "phir se chalao", "fir se chalao",
        "चालू करो", "चालू कर दो", "प्ले करो", "प्ले कर दो", "रिज्यूम करो", "फिर से चलाओ",
    )
    private val NEXT = listOf("agla", "agli", "agle", "next", "अगला", "अगली", "अगले", "नेक्स्ट")
    private val PREVIOUS = listOf("pichla", "pichli", "pichhla", "previous", "पिछला", "पिछली", "प्रीवियस")
    private val PLAY_VERB = listOf(
        "chalao", "chala do", "lagao", "laga do", "sunao", "play karo", "karo", "dikhao",
        "चलाओ", "चला दो", "लगाओ", "लगा दो", "सुनाओ", "प्ले करो", "करो", "दिखाओ",
    )
    private val A_BIT = listOf("thoda", "thodi", "aur", "थोड़ा", "थोड़ी", "और")
    private val VOLUME = listOf("awaaz", "awaz", "aawaz", "aawaaz", "volume", "आवाज", "आवाज़", "वॉल्यूम", "वॉल्युम")
    private val LOUDER = listOf(
        "badhao", "badha do", "tez karo", "tez kar do", "zyada karo", "jyada karo", "up karo", "badhaiye",
        "बढ़ाओ", "बढ़ा दो", "तेज करो", "तेज़ करो", "तेज कर दो", "ज्यादा करो", "ज़्यादा करो", "बढ़ाइए",
    )
    private val QUIETER = listOf(
        "kam karo", "kam kar do", "dheere karo", "dhire karo", "ghatao", "ghata do", "down karo", "kam kijiye",
        "कम करो", "कम कर दो", "धीरे करो", "घटाओ", "घटा दो", "कम कीजिए",
    )
    private val THEM = listOf("usko", "unko", "use", "unhe", "unhen", "usse", "उसको", "उनको", "उसे", "उन्हें", "उन्हे")
    private val TYPE_VERB = listOf("likho", "likh do", "likhiye", "type karo", "type kar do", "लिखो", "लिख दो", "लिखिए", "टाइप करो", "टाइप कर दो")
    private val MESSAGE_WORDS = setOf("message", "मैसेज", "संदेश", "kuch", "कुछ", "yahan", "यहाँ")
    private val SEND = listOf(
        "bhej do", "bhejo", "send karo", "send kar do", "send", "message bhej do", "message bhejo",
        "भेज दो", "भेजो", "सेंड करो", "सेंड कर दो", "मैसेज भेज दो", "मैसेज भेजो",
    ).map(::normalizeSpeech).toSet()
}
