package com.saathi.backend.brain

import com.saathi.backend.memory.ShortMemory
import com.saathi.backend.task.KeepScrolling
import com.saathi.backend.task.SendHere
import com.saathi.backend.task.TypeHere
import com.saathi.backend.task.WhatsAppSend
import com.saathi.backend.task.YouTubePlay
import com.saathi.protocol.CallContact
import com.saathi.protocol.MediaCommand
import com.saathi.protocol.MediaControl
import com.saathi.protocol.OpenApp
import com.saathi.protocol.PressKey
import com.saathi.protocol.ScrollDirection
import com.saathi.protocol.ScrollScreen
import com.saathi.protocol.SystemKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class QuickCommandsTest {

    private val none = ShortMemory.Facts()
    private val known = ShortMemory.Facts(contact = "Ramesh", media = "hanuman chalisa", appName = "YouTube", appKey = "youtube")

    private fun action(said: String, facts: ShortMemory.Facts = none) = assertIs<Quick.Act>(QuickCommands.match(said, facts), said).action

    @Test
    fun scrolling() {
        for (said in listOf("neeche scroll karo", "नीचे करो", "Maya neeche jao", "scroll down", "स्क्रॉल नीचे करो", "screen ko neeche karo"))
            assertEquals(ScrollScreen(ScrollDirection.DOWN), action(said), said)
        for (said in listOf("upar scroll karo", "ऊपर करो", "scroll up"))
            assertEquals(ScrollScreen(ScrollDirection.UP), action(said), said)
    }

    @Test
    fun media() {
        val cases = mapOf(
            "video roko" to MediaCommand.PAUSE, "pause karo" to MediaCommand.PAUSE, "गाना बंद करो" to MediaCommand.PAUSE,
            "video chalu karo" to MediaCommand.PLAY, "play karo" to MediaCommand.PLAY,
            "agla video" to MediaCommand.NEXT, "अगला गाना लगाओ" to MediaCommand.NEXT, "next karo" to MediaCommand.NEXT,
            "pichla gaana chalao" to MediaCommand.PREVIOUS,
            "awaaz badhao" to MediaCommand.VOLUME_UP, "आवाज़ थोड़ी बढ़ाओ" to MediaCommand.VOLUME_UP, "volume tez karo" to MediaCommand.VOLUME_UP,
            "awaaz kam karo" to MediaCommand.VOLUME_DOWN, "आवाज़ धीरे करो" to MediaCommand.VOLUME_DOWN,
            "video aage karo" to MediaCommand.FORWARD, "peeche karo" to MediaCommand.REWIND,
        )
        for ((said, command) in cases) assertEquals(MediaControl(command), action(said), said)
    }

    @Test
    fun keys() {
        assertEquals(PressKey(SystemKey.BACK), action("wapas jao"))
        assertEquals(PressKey(SystemKey.BACK), action("पीछे जाओ"))
        assertEquals(PressKey(SystemKey.HOME), action("home screen par jao"))
    }

    @Test
    fun rememberedThings() {
        assertEquals(CallContact("Ramesh"), action("usko call karo", known))
        assertEquals(CallContact("Ramesh"), action("उनको फिर से फोन लगाओ", known))
        assertIs<WhatsAppSend>(assertIs<Quick.Run>(QuickCommands.match("usko whatsapp par main aa raha hoon bhejo", known)).recipe)
        assertIs<YouTubePlay>(assertIs<Quick.Run>(QuickCommands.match("wahi gaana phir se lagao", known)).recipe)
        assertIs<YouTubePlay>(assertIs<Quick.Run>(QuickCommands.match("फिर से वही भजन चलाओ", known)).recipe)
        assertEquals(OpenApp("YouTube", appKey = "youtube"), action("wahi app kholo", known))
        // Nothing remembered: ask, never guess.
        assertIs<Quick.Say>(QuickCommands.match("usko call karo", none))
        assertNull(QuickCommands.match("wahi gaana lagao", none), "falls through to the rules as a new search")
    }

    @Test
    fun typingAndSending() {
        assertEquals("main aa raha hoon", (assertIs<Quick.Run>(QuickCommands.match("main aa raha hoon likho", none)).recipe as? TypeHere)?.let { "main aa raha hoon" })
        assertIs<TypeHere>(assertIs<Quick.Run>(QuickCommands.match("likho ki khana kha liya", none)).recipe)
        assertIs<SendHere>(assertIs<Quick.Run>(QuickCommands.match("bhej do", none)).recipe)
        assertIs<SendHere>(assertIs<Quick.Run>(QuickCommands.match("सेंड करो", none)).recipe)
    }

    @Test
    fun leavesOtherCommandsToTheRules() {
        for (said in listOf(
            "Ramesh ko WhatsApp par main aa raha hoon likho", // the WhatsApp rule
            "YouTube par Hanuman Chalisa chalao", // the YouTube recipe
            "mat bhejo", "na bhejo", // never a send
            "neeche wala button dabao", // not a scroll
            "WhatsApp kholo", "Ramesh ko call karo", "settings mein font bada karo",
        )) assertNull(QuickCommands.match(said, known), said)
    }

    @Test
    fun keepScrollingRunsUntilStopped() {
        for (said in listOf(
            "scroll karte raho", "neeche scroll karte raho", "lagatar scroll karo", "infinite scroll karo",
            "reels scroll karte raho", "लगातार स्क्रॉल करो", "स्क्रॉल करते रहो",
        )) {
            val run = assertIs<Quick.Run>(QuickCommands.match(said, none), said)
            assertIs<KeepScrolling>(run.recipe, said)
        }
        // A plain scroll is still one scroll.
        assertIs<Quick.Act>(QuickCommands.match("neeche scroll karo", none))
    }

    @Test
    fun keepScrollingInANamedAppOpensItFirst() {
        val run = assertIs<Quick.Run>(QuickCommands.match("youtube par infinite scroll karo", none))
        val recipe = assertIs<KeepScrolling>(run.recipe)
        val phone = object : com.saathi.backend.task.TaskScope {
            val actions = mutableListOf<com.saathi.protocol.DeviceAction>()
            override suspend fun act(action: com.saathi.protocol.DeviceAction): com.saathi.protocol.ActionResult {
                actions += action
                return com.saathi.protocol.ActionResult("r", com.saathi.protocol.ActionStatus.CANCELLED)
            }
            override suspend fun say(text: String, inUserLanguage: Boolean) = Unit
        }
        kotlinx.coroutines.runBlocking { recipe.run(phone) }
        assertEquals("youtube", (phone.actions.first() as OpenApp).appKey)
    }
}
