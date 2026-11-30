package com.saathi.protocol

/**
 * Apps Maya knows by name, in Hindi and English, with their usual package names.
 * The backend uses the aliases to recognise "व्हाट्सऐप खोलो" / "open WhatsApp"; the phone uses the
 * packages (and, for system apps that differ per brand, a generic Android intent) to open them.
 *
 * Aliases are compared after [normalizeSpeech], so write them lowercase and without nuktas.
 */
data class KnownApp(
    val key: String,
    /** Name as Maya says it. */
    val hindiName: String,
    val packages: List<String>,
    val aliases: List<String>,
)

object KnownApps {
    val all: List<KnownApp> = listOf(
        KnownApp("whatsapp", "व्हाट्सऐप", listOf("com.whatsapp", "com.whatsapp.w4b"),
            listOf("whatsapp", "whats app", "watsapp", "whatsap", "व्हाट्सऐप", "व्हाट्सएप", "वॉट्सऐप", "वॉट्सएप", "व्हाट्सअप", "वाट्सएप", "व्हाट्सप")),
        KnownApp("youtube", "यूट्यूब", listOf("com.google.android.youtube"),
            listOf("youtube", "you tube", "यूट्यूब", "यू ट्यूब", "युट्युब")),
        KnownApp("phonepe", "फ़ोनपे", listOf("com.phonepe.app"),
            listOf("phonepe", "phone pe", "फोनपे", "फोन पे")),
        KnownApp("gpay", "गूगल पे", listOf("com.google.android.apps.nbu.paisa.user"),
            listOf("google pay", "gpay", "g pay", "गूगल पे", "जीपे", "जी पे")),
        KnownApp("paytm", "पेटीएम", listOf("net.one97.paytm"), listOf("paytm", "पेटीएम")),
        KnownApp("phone", "फ़ोन", listOf("com.google.android.dialer", "com.android.dialer", "com.samsung.android.dialer"),
            listOf("phone", "dialer", "फोन", "डायलर")),
        KnownApp("camera", "कैमरा", emptyList(), listOf("camera", "कैमरा", "कैमरे")),
        KnownApp("gallery", "गैलरी", listOf("com.google.android.apps.photos", "com.miui.gallery", "com.sec.android.gallery3d", "com.coloros.gallery3d", "com.oneplus.gallery"),
            listOf("gallery", "photos", "photo", "गैलरी", "फोटो", "फोटोज")),
        KnownApp("settings", "सेटिंग्स", emptyList(), listOf("settings", "setting", "सेटिंग", "सेटिंग्स")),
        KnownApp("chrome", "क्रोम", listOf("com.android.chrome"), listOf("chrome", "google chrome", "क्रोम", "internet", "इंटरनेट")),
        KnownApp("maps", "मैप्स", listOf("com.google.android.apps.maps"), listOf("maps", "map", "google maps", "google map", "मैप", "मैप्स", "नक्शा")),
        KnownApp("gmail", "जीमेल", listOf("com.google.android.gm"), listOf("gmail", "जीमेल", "email", "ईमेल")),
        KnownApp("playstore", "प्ले स्टोर", listOf("com.android.vending"), listOf("play store", "playstore", "प्ले स्टोर")),
        KnownApp("calculator", "कैलकुलेटर", listOf("com.google.android.calculator", "com.miui.calculator", "com.sec.android.app.popupcalculator", "com.coloros.calculator", "com.oneplus.calculator"),
            listOf("calculator", "कैलकुलेटर", "कैलक्युलेटर")),
        KnownApp("clock", "घड़ी", listOf("com.google.android.deskclock", "com.android.deskclock", "com.sec.android.app.clockpackage"),
            listOf("clock", "alarm", "घडी", "अलार्म")),
        KnownApp("calendar", "कैलेंडर", listOf("com.google.android.calendar", "com.samsung.android.calendar"), listOf("calendar", "कैलेंडर", "कैलेंडर")),
        KnownApp("contacts", "कॉन्टैक्ट्स", listOf("com.google.android.contacts", "com.android.contacts", "com.samsung.android.app.contacts"),
            listOf("contacts", "contact", "कॉन्टैक्ट", "कॉन्टैक्ट्स", "संपर्क")),
        KnownApp("messages", "मैसेज", listOf("com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms"),
            listOf("messages", "message", "sms", "मैसेज", "मेसेज", "संदेश")),
        KnownApp("facebook", "फ़ेसबुक", listOf("com.facebook.katana", "com.facebook.lite"), listOf("facebook", "फेसबुक")),
        KnownApp("instagram", "इंस्टाग्राम", listOf("com.instagram.android"), listOf("instagram", "insta", "इंस्टाग्राम", "इंस्टा")),
        KnownApp("jiosaavn", "जियोसावन", listOf("com.jio.media.jiobeats"), listOf("jiosaavn", "jio saavn", "saavn", "जियोसावन", "जियो सावन")),
        KnownApp("spotify", "स्पॉटिफ़ाई", listOf("com.spotify.music"), listOf("spotify", "स्पॉटिफाई", "स्पोटिफाई")),
    )

    fun byKey(key: String): KnownApp? = all.firstOrNull { it.key == key }

    /** The known app named in [normalizedText] (longest alias wins: "phone pe" beats "phone"). */
    fun find(normalizedText: String): KnownApp? {
        val padded = " $normalizedText "
        return all.flatMap { app -> app.aliases.map { normalizeSpeech(it) to app } }
            .filter { (alias, _) -> " $alias " in padded }
            .maxByOrNull { (alias, _) -> alias.length }
            ?.second
    }
}

/**
 * Lowercases, removes nuktas (फ़ → फ, ज़ → ज, ड़ → ड) and Devanagari/ASCII punctuation, and collapses
 * spaces, so speech-to-text output in either script can be matched against plain word lists.
 */
fun normalizeSpeech(text: String): String =
    text.lowercase()
        .replace("़", "") // nukta
        .replace(Regex("[\\p{P}\\p{S}।॥]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
