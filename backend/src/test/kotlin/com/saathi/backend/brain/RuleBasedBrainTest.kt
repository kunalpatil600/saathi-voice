package com.saathi.backend.brain

import com.saathi.protocol.CallContact
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.Navigate
import com.saathi.protocol.OpenApp
import com.saathi.protocol.WhatsAppMessage
import com.saathi.protocol.YouTubeSearch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleBasedBrainTest {

    private val brain = RuleBasedBrain()
    private fun ask(text: String) = runBlocking { brain.reply(text, null) }
    private fun action(text: String): DeviceAction? = ask(text).action

    @Test
    fun opensKnownAppsInAnyScript() {
        val whatsapp = OpenApp("व्हाट्सऐप", appKey = "whatsapp")
        assertEquals(whatsapp, action("WhatsApp kholo"))
        assertEquals(whatsapp, action("व्हाट्सएप खोलो।"))
        assertEquals(whatsapp, action("Hey Maya, open WhatsApp."))
        assertEquals(whatsapp, action("Maya zara WhatsApp khol do"))
        assertEquals(whatsapp, action("WhatsApp"))
        assertEquals("youtube", (action("YouTube chalao") as OpenApp).appKey)
        assertEquals("phonepe", (action("Phone pe kholo") as OpenApp).appKey)
        assertEquals("camera", (action("कैमरा चालू करो") as OpenApp).appKey)
        assertEquals("ठीक है, व्हाट्सऐप खोल रही हूँ।", ask("WhatsApp kholo").text)
    }

    @Test
    fun unknownAppIsPassedByName() {
        assertEquals(OpenApp("Flipkart", appKey = null), action("flipkart kholo"))
        assertEquals(OpenApp("Flipkart", appKey = null), action("flipkart app kholo"), "\"app\" is not part of the name")
        assertEquals(OpenApp("Jio Tv", appKey = null), action("jio tv kholo"))
        assertEquals(OpenApp("Dream 11", appKey = null), action("open dream 11"))
    }

    private val withAgent = RuleBasedBrain(agentAvailable = true)
    private fun intentWithAgent(text: String) = runBlocking { withAgent.reply(text, null) }.intent

    @Test
    fun websitesVideosAndSwitchesAreNotApps() {
        // These used to become OpenApp("Spacex Ki Website")…, which the phone can't find: they are jobs for the agent.
        for (said in listOf(
            "spacex ki website kholo", "SpaceX website kholo", "open spacex website", "modi ka bhashan chalao",
            "torch chalu karo", "bluetooth chalu karo", "amazon par naya phone dikhao", "pm kisan ka status page kholo",
            "स्पेसएक्स की वेबसाइट खोलो", "बिजली बिल वाला पेज खोलो",
        )) {
            assertEquals("fallback", ask(said).intent, said)
            assertEquals("fallback", intentWithAgent(said), said)
        }
    }

    @Test
    fun aJobInsideAKnownAppGoesToTheAgentWhenThereIsOne() {
        val said = "chrome mein spacex ki website kholo"
        assertEquals("fallback", intentWithAgent(said), "the agent opens Chrome and the site")
        assertEquals(OpenApp("क्रोम", appKey = "chrome"), action(said), "no agent: opening Chrome is the best the rules can do")
        // Just the app, any way it is said, opens it in both cases.
        for (justTheApp in listOf("whatsapp kholo", "mera whatsapp app kholo", "youtube chalao", "camera chalu karo", "phone pe kholo")) {
            assertEquals("open_app", intentWithAgent(justTheApp), justTheApp)
        }
    }

    @Test
    fun callsAContact() {
        assertEquals(CallContact("Ramesh"), action("Ramesh ko call karo"))
        assertEquals(CallContact("बेटा"), action("मेरे बेटा को फ़ोन लगाओ"))
        assertEquals(CallContact("Sunita"), action("Call Sunita"))
        assertEquals(CallContact("Mummy"), action("mummy ko phone lagao"))
        assertTrue(ask("Ramesh ko call karo").text.startsWith("Ramesh का नंबर"))
    }

    @Test
    fun searchesYouTube() {
        assertEquals(YouTubeSearch("kishore kumar ke gaane"), action("Kishore Kumar ke gaane chalao"))
        assertEquals(YouTubeSearch("हनुमान चालीसा"), action("यूट्यूब पर हनुमान चालीसा चलाओ"))
        assertEquals(YouTubeSearch("bhajan"), action("YouTube par bhajan lagao"))
        assertEquals(YouTubeSearch("old hindi songs"), action("Play old Hindi songs on YouTube"))
        assertEquals(YouTubeSearch("सुबह के भजन"), action("सुबह के भजन सुनाओ"))
    }

    @Test
    fun videosArePlayedByTheRecipeNotLeftToTheAgent() {
        // Found on the tablet: these went to the agent, which searched and then scrolled instead of playing.
        for (said in listOf("comedy video chalao", "koi comedy video lagao", "youtube kholo aur comedy video chalao", "कॉमेडी वीडियो चलाओ")) {
            assertEquals("youtube_search", intentWithAgent(said), said)
        }
        assertEquals(YouTubeSearch("comedy video"), action("koi comedy video lagao"))
        assertEquals(YouTubeSearch("comedy video"), action("youtube kholo aur comedy video chalao"))
    }

    @Test
    fun howTheUserAskedIsNotPartOfTheSearch() {
        assertEquals(YouTubeSearch("comedy video"), action("youtube pe comedy video search karke play karo"))
        assertEquals(YouTubeSearch("comedy video"), action("youtube par comedy video search karo aur play karo"))
        assertEquals(YouTubeSearch("tom aur jerry"), action("youtube par tom aur jerry chalao"), "an 'aur' inside the name stays")
        assertEquals(YouTubeSearch("कॉमेडी वीडियो"), action("यूट्यूब पर कॉमेडी वीडियो सर्च करके चलाओ"))
    }

    @Test
    fun aVideoWithoutSearchWordsIsTheOneOnScreen() {
        for (said in listOf("ye video chalao", "is video ko chalao", "वीडियो चलाओ")) {
            assertEquals(null, action(said), said)
        }
    }

    @Test
    fun navigates() {
        assertEquals(Navigate("Railway Station"), action("railway station ka rasta dikhao"))
        assertEquals(Navigate("एम्स अस्पताल"), action("मुझे एम्स अस्पताल जाना है"))
        assertEquals(Navigate("India Gate"), action("Navigate to India Gate"))
    }

    @Test
    fun writesWhatsAppMessages() {
        assertEquals(WhatsAppMessage("Ramesh", "main aa raha hoon"), action("WhatsApp par Ramesh ko main aa raha hoon bhejo"))
        assertEquals(WhatsAppMessage("Ramesh", "main aa raha hoon"), action("Ramesh ko WhatsApp par likho ki main aa raha hoon"))
        assertEquals(WhatsAppMessage("रमेश", "खाना खा लिया"), action("रमेश को व्हाट्सएप पर खाना खा लिया भेजो"))
        assertEquals(WhatsAppMessage("Beta", ""), action("beta ko whatsapp karo"))
        assertTrue(ask("Ramesh ko WhatsApp par likho ki main aa raha hoon").text.contains("पूछूँगी"))
    }

    @Test
    fun answersQuestionsAboutMaya() {
        assertEquals("who_are_you", ask("Tum kaun ho?").intent)
        assertEquals("who_are_you", ask("आपका नाम क्या है").intent)
        assertEquals("what_can_you_do", ask("What can you do?").intent)
        assertEquals("greeting", ask("Namaste Maya").intent)
        assertEquals("thanks", ask("धन्यवाद").intent)
        assertNull(ask("Tum kaun ho?").action)
    }

    @Test
    fun politelyRefusesTheRest() {
        val reply = ask("Aaj mausam kaisa hai")
        assertEquals("fallback", reply.intent)
        assertNull(reply.action)
        assertTrue(reply.text.startsWith("माफ़ कीजिए"))
    }
}
