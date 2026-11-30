package com.saathi.backend.task

import com.saathi.protocol.ActionErrorCodes
import com.saathi.protocol.ActionResult
import com.saathi.protocol.ActionStatus
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.ReadScreen
import com.saathi.protocol.ScreenElement
import com.saathi.protocol.ScreenState
import com.saathi.protocol.TapElement
import com.saathi.protocol.TaskOutcome
import com.saathi.protocol.WhatsAppMessage
import com.saathi.protocol.YouTubeSearch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecipesTest {

    /** Answers each action with [answer]; records what was asked and said. */
    private class FakeTask(private val answer: (DeviceAction) -> ActionResult) : TaskScope {
        val actions = mutableListOf<DeviceAction>()
        val said = mutableListOf<String>()
        override suspend fun act(action: DeviceAction): ActionResult = answer(action).also { actions += action }
        override suspend fun say(text: String, inUserLanguage: Boolean) { said += text }
    }

    private fun ok(screen: ScreenState? = null) = ActionResult("r", ActionStatus.OK, screen = screen)
    private fun error(code: String, status: ActionStatus = ActionStatus.ERROR) = ActionResult("r", status, code)

    private fun screen(pkg: String, vararg labels: String) = ScreenState(
        observationId = "o1",
        packageName = pkg,
        width = 1080,
        height = 2400,
        elements = labels.mapIndexed { i, label -> ScreenElement(i, "Button", label, clickable = true, x = 0, y = 0) },
    )

    private val chat = screen("com.whatsapp", "Back", "Ramesh", "Voice call", "Message", "Emoji", "Send")
    private val message = WhatsAppMessage("Ramesh", "main aa raha hoon")

    @Test
    fun whatsAppSendTapsSendAfterTheChatOpens() = runTest {
        val task = FakeTask { action -> if (action == ReadScreen) ok(chat) else ok() }
        assertEquals(TaskOutcome.DONE, WhatsAppSend(message).run(task))
        assertEquals(listOf(message, ReadScreen, TapElement("o1", 5)), task.actions)
        assertEquals(listOf("संदेश भेज दिया।"), task.said)
    }

    @Test
    fun whatsAppSendStopsWhenTheUserSaysNo() = runTest {
        val task = FakeTask { action ->
            when (action) {
                ReadScreen -> ok(chat)
                is TapElement -> error(ActionErrorCodes.USER_DECLINED, ActionStatus.REFUSED)
                else -> ok()
            }
        }
        assertEquals(TaskOutcome.DECLINED, WhatsAppSend(message).run(task))
        assertTrue(task.said.single().contains("नहीं भेजा"))
    }

    @Test
    fun whatsAppSendWithoutScreenAccessLeavesSendToTheUser() = runTest {
        val task = FakeTask { action -> if (action == ReadScreen) error(ActionErrorCodes.NO_SCREEN_ACCESS) else ok() }
        assertEquals(TaskOutcome.FAILED, WhatsAppSend(message).run(task))
        assertEquals(listOf(message, ReadScreen), task.actions, "no tap without screen access")
        assertTrue(task.said.single().contains("हरा बटन"))
    }

    @Test
    fun whatsAppSendWaitsForWhatsAppToOpen() = runTest {
        var reads = 0
        val task = FakeTask { action ->
            if (action == ReadScreen) ok(if (++reads < 3) screen("com.saathi.app", "Send") else chat) else ok()
        }
        assertEquals(TaskOutcome.DONE, WhatsAppSend(message).run(task))
        assertEquals(3, reads, "a Send button in another app is not WhatsApp's")
    }

    @Test
    fun failedIntentEndsTheTaskQuietly() = runTest {
        val task = FakeTask { error(ActionErrorCodes.CONTACT_NOT_FOUND) }
        assertEquals(TaskOutcome.FAILED, WhatsAppSend(message).run(task))
        assertEquals(listOf<DeviceAction>(message), task.actions)
        assertTrue(task.said.isEmpty(), "the phone already shows why")
    }

    private fun element(i: Int, label: String, clickable: Boolean) = ScreenElement(i, "View", label, clickable = clickable, x = 0, y = 0)

    /** The order YouTube's search results came in on a real phone (2026-11-28), with an ad card added. */
    private val results = ScreenState(
        observationId = "o1",
        packageName = YouTubePlay.PACKAGE,
        width = 1084,
        height = 2412,
        elements = listOf(
            element(1, "बरनउँ रघुबर बिमल जसु 9:25", clickable = true), // mini player from last time
            element(2, "Navigate up", clickable = true),
            element(3, "hanuman", clickable = true),
            element(7, "", clickable = false),
            element(8, "Buy shoes now", clickable = true),
            element(9, "1 minute, 2 seconds", clickable = false),
            element(10, "Sponsored", clickable = false),
            element(11, "Action menu", clickable = true),
            element(12, "श्री हनुमान चालीसा | Shree Hanuman Chalisa", clickable = true),
            element(13, "9 minutes, 42 seconds", clickable = false),
            element(14, "9:42", clickable = false),
            element(15, "Go to channel T-Series Bhakti Sagar", clickable = true),
            element(16, "T-Series Bhakti Sagar, 5.9 billion views, 15 years ago", clickable = false),
            element(17, "Action menu", clickable = true),
        ),
    )

    @Test
    fun youTubePlaysTheFirstVideoThatIsNotAnAd() = runTest {
        val task = FakeTask { action -> if (action == ReadScreen) ok(results) else ok() }
        assertEquals(TaskOutcome.DONE, YouTubePlay(YouTubeSearch("hanuman chalisa")).run(task))
        assertEquals(TapElement("o1", 12), task.actions.last(), "not the mini player, not the ad")
    }

    @Test
    fun videoCardsAreRecognised() {
        assertEquals(0, YouTubePlay.firstVideo(screen(YouTubePlay.PACKAGE, "भजन - 5 मिनट - वीडियो चलाएं")))
        assertNull(YouTubePlay.firstVideo(screen(YouTubePlay.PACKAGE, "Search", "Filters", "Subscribe")))
        assertNull(YouTubePlay.firstVideo(results.copy(packageName = "com.other")))
    }

    @Test
    fun recipesAreChosenByAction() {
        assertTrue(Recipes.forAction(message) is WhatsAppSend)
        assertNull(Recipes.forAction(WhatsAppMessage("Ramesh", "")), "an empty message just opens the chat")
        assertTrue(Recipes.forAction(YouTubeSearch("bhajan")) is YouTubePlay)
    }

    @Test
    fun youTubeWaitsForThisSearchsResultsNotTheLastOnes() = runTest {
        fun page(query: String, title: String) = ScreenState(
            observationId = "o-$query",
            packageName = YouTubePlay.PACKAGE,
            width = 1084,
            height = 2412,
            elements = listOf(
                element(1, query, clickable = true),
                element(2, title, clickable = true),
                element(3, "4 minutes, 2 seconds", clickable = false),
            ),
        )
        var reads = 0
        val task = FakeTask { action ->
            if (action == ReadScreen) ok(if (++reads < 3) page("old bhajan", "Old") else page("hanuman chalisa", "New")) else ok()
        }
        assertEquals(TaskOutcome.DONE, YouTubePlay(YouTubeSearch("Hanuman Chalisa")).run(task))
        assertEquals(TapElement("o-hanuman chalisa", 2), task.actions.last(), "never taps the previous search's results")
    }

    @Test
    fun aMovingScreenIsRetriedThreeTimes() = runTest {
        var taps = 0
        val task = FakeTask { action ->
            when (action) {
                ReadScreen -> ok(chat)
                is TapElement -> if (++taps < 3) error(ActionErrorCodes.STALE_SCREEN) else ok()
                else -> ok()
            }
        }
        assertEquals(TaskOutcome.DONE, WhatsAppSend(message).run(task))
        assertEquals(3, taps)
    }
}
