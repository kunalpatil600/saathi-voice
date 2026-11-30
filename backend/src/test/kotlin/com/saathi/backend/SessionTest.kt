package com.saathi.backend

import com.saathi.backend.auth.UserRecord
import com.saathi.backend.brain.RuleBasedBrain
import com.saathi.backend.speech.SttException
import com.saathi.backend.speech.SttFailure
import com.saathi.backend.speech.SttResult
import com.saathi.protocol.ScrollScreen
import com.saathi.protocol.ActionErrorCodes
import com.saathi.protocol.ActionRequest
import com.saathi.protocol.ActionResult
import com.saathi.protocol.ActionStatus
import com.saathi.protocol.ReadScreen
import com.saathi.protocol.ScreenElement
import com.saathi.protocol.ScreenState
import com.saathi.protocol.StopTask
import com.saathi.protocol.TapElement
import com.saathi.protocol.TaskEnded
import com.saathi.protocol.TaskOutcome
import com.saathi.protocol.TaskStarted
import com.saathi.protocol.WhatsAppMessage
import com.saathi.protocol.AudioCodec
import com.saathi.protocol.AudioFrame
import com.saathi.protocol.Hello
import com.saathi.protocol.HelloAck
import com.saathi.protocol.MayaState
import com.saathi.protocol.OpenApp
import com.saathi.protocol.Reply
import com.saathi.protocol.PROTOCOL_VERSION
import com.saathi.protocol.ServerError
import com.saathi.protocol.ServerMessage
import com.saathi.protocol.SessionErrorCodes
import com.saathi.protocol.StateChanged
import com.saathi.protocol.Transcript
import com.saathi.protocol.UtteranceEnd
import com.saathi.protocol.UtteranceStart
import com.saathi.protocol.UtteranceTrigger
import com.saathi.protocol.VoiceLimits
import com.saathi.protocol.decodeServer
import com.saathi.protocol.encodeClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SessionTest {

    private val auth = testAuthService()
    private val accessToken = auth.tokens.issue(UserRecord(UUID.randomUUID(), "kamla@example.com", "x", "Kamla")).accessToken
    private val stt = FakeStt()

    private fun ApplicationTestBuilder.setUp() = application { module(auth, stt, RuleBasedBrain()) }

    private suspend fun ApplicationTestBuilder.session(
        token: String? = accessToken,
        block: suspend DefaultClientWebSocketSession.() -> Unit,
    ) {
        val ws = createClient { install(WebSockets) }
        ws.webSocket("/v1/session", request = { if (token != null) header(HttpHeaders.Authorization, "Bearer $token") }) {
            send(Frame.Text(encodeClient(Hello(PROTOCOL_VERSION, "dev-1", "0.1.0", 34, "hi-IN"))))
            assertIs<HelloAck>(receive())
            assertEquals(MayaState.IDLE, (receive() as StateChanged).state)
            block()
        }
    }

    private suspend fun DefaultClientWebSocketSession.receive(): ServerMessage =
        decodeServer((incoming.receive() as Frame.Text).readText())

    /** Sends one utterance of [seconds] of silence-shaped PCM in 100 ms frames. */
    private suspend fun DefaultClientWebSocketSession.speak(id: String, seconds: Double) {
        send(Frame.Text(encodeClient(UtteranceStart(id, AudioCodec.PCM16, VoiceLimits.SAMPLE_RATE_HZ, UtteranceTrigger.WAKE_WORD))))
        val totalBytes = (VoiceLimits.SAMPLE_RATE_HZ * 2 * seconds).toInt()
        val chunk = ByteArray(3200) { (it % 7).toByte() }
        var sent = 0
        while (sent < totalBytes) {
            val size = minOf(chunk.size, totalBytes - sent)
            send(Frame.Binary(true, AudioFrame(AudioFrame.Kind.MIC, id, chunk.copyOf(size)).encode()))
            sent += size
        }
        send(Frame.Text(encodeClient(UtteranceEnd(id))))
    }

    @Test
    fun healthIsOk() = testApplication {
        setUp()
        assertEquals("ok", client.get("/health").bodyAsText())
    }

    @Test
    fun sessionRequiresAValidAccessToken() = testApplication {
        setUp()
        assertFails { session(token = null) {} }
        assertFails { session(token = "not-a-token") {} }
        val refreshToken = auth.tokens.issue(UserRecord(UUID.randomUUID(), "a@b.c", "x", null)).refreshToken
        assertFails("a refresh token must not open a session") { session(token = refreshToken) {} }
    }

    @Test
    fun utteranceIsTranscribed() = testApplication {
        setUp()
        session {
            speak("u1", seconds = 1.5)
            assertEquals(MayaState.LISTENING, (receive() as StateChanged).state)
            assertEquals(MayaState.THINKING, (receive() as StateChanged).state)
            val transcript = assertIs<Transcript>(receive())
            assertEquals("u1", transcript.utteranceId)
            assertEquals("व्हाट्सऐप खोलो", transcript.text)
            assertEquals("hi-IN", transcript.language)
            val reply = assertIs<Reply>(receive())
            assertEquals("u1", reply.utteranceId)
            assertEquals("ठीक है, व्हाट्सऐप खोल रही हूँ।", reply.text)
            val action = assertIs<ActionRequest>(receive()).action
            assertEquals(OpenApp("व्हाट्सऐप", appKey = "whatsapp"), action)
            assertEquals(MayaState.IDLE, (receive() as StateChanged).state)
        }
        assertEquals(listOf<Pair<Int, String?>>(48_000 to "hi-IN"), stt.calls, "all audio reached STT with the hello language")
    }

    @Test
    fun tooShortUtteranceIsNoSpeechWithoutCallingStt() = testApplication {
        setUp()
        session {
            speak("u1", seconds = 0.1)
            assertEquals(MayaState.LISTENING, (receive() as StateChanged).state)
            assertEquals(SessionErrorCodes.NO_SPEECH, assertIs<ServerError>(receive()).code)
            assertEquals(MayaState.OOPS, (receive() as StateChanged).state)
        }
        assertTrue(stt.calls.isEmpty())
    }

    @Test
    fun blankTranscriptIsNoSpeech() = testApplication {
        stt.behaviour = { SttResult("  ", null) }
        setUp()
        session {
            speak("u1", seconds = 1.0)
            receive(); receive() // listening, thinking
            assertEquals(SessionErrorCodes.NO_SPEECH, assertIs<ServerError>(receive()).code)
        }
    }

    @Test
    fun overlongUtteranceIsRejected() = testApplication {
        setUp()
        session {
            speak("u1", seconds = VoiceLimits.MAX_UTTERANCE_SECONDS + 1.0)
            receive() // listening
            val error = assertIs<ServerError>(receive())
            assertEquals(SessionErrorCodes.AUDIO_TOO_LONG, error.code)
            assertEquals("u1", error.utteranceId)
        }
        assertTrue(stt.calls.isEmpty())
    }

    @Test
    fun sttOutageAndRejectionMapToDifferentCodes() = testApplication {
        setUp()
        session {
            stt.behaviour = { throw SttException(SttFailure.UNAVAILABLE, "down") }
            speak("u1", seconds = 1.0)
            receive(); receive()
            assertEquals(SessionErrorCodes.STT_UNAVAILABLE, assertIs<ServerError>(receive()).code)
            assertEquals(MayaState.OOPS, (receive() as StateChanged).state)

            stt.behaviour = { throw SttException(SttFailure.REJECTED_AUDIO, "bad") }
            speak("u2", seconds = 1.0)
            receive(); receive()
            assertEquals(SessionErrorCodes.STT_FAILED, assertIs<ServerError>(receive()).code)
        }
    }

    @Test
    fun wrongSampleRateIsBadAudio() = testApplication {
        setUp()
        session {
            send(Frame.Text(encodeClient(UtteranceStart("u1", AudioCodec.PCM16, 44_100, UtteranceTrigger.TALK_BUTTON))))
            assertEquals(SessionErrorCodes.BAD_AUDIO, assertIs<ServerError>(receive()).code)
        }
    }

    /** Next message that is not a state change (their order against task messages is not fixed). */
    private suspend fun DefaultClientWebSocketSession.next(): ServerMessage {
        while (true) receive().takeIf { it !is StateChanged }?.let { return it }
    }

    private suspend fun DefaultClientWebSocketSession.answer(request: ActionRequest, result: ActionResult) =
        send(Frame.Text(encodeClient(result.copy(requestId = request.requestId))))

    private val chat = ScreenState(
        observationId = "o1",
        packageName = "com.whatsapp",
        width = 1080,
        height = 2400,
        elements = listOf(
            ScreenElement(0, "EditText", "Message", clickable = true, editable = true, x = 400, y = 2200),
            ScreenElement(1, "ImageButton", "Send", clickable = true, x = 1000, y = 2200),
        ),
    )

    @Test
    fun whatsAppMessageRunsTheSendRecipe() = testApplication {
        stt.behaviour = { com.saathi.backend.speech.SttResult("Ramesh ko WhatsApp par main aa raha hoon bhejo", "hi-IN") }
        setUp()
        session {
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next())
            assertIs<Reply>(next())
            val task = assertIs<TaskStarted>(next())

            val open = assertIs<ActionRequest>(next())
            assertEquals(WhatsAppMessage("Ramesh", "main aa raha hoon"), open.action)
            assertEquals(task.taskId, open.taskId)
            answer(open, ActionResult("", ActionStatus.OK))

            val read = assertIs<ActionRequest>(next())
            assertEquals(ReadScreen, read.action)
            answer(read, ActionResult("", ActionStatus.OK, screen = chat))

            val tap = assertIs<ActionRequest>(next())
            assertEquals(TapElement("o1", 1), tap.action)
            answer(tap, ActionResult("", ActionStatus.OK))

            val done = assertIs<Reply>(next())
            assertEquals(task.taskId, done.utteranceId)
            assertEquals(TaskEnded(task.taskId, TaskOutcome.DONE), next())
        }
    }

    @Test
    fun stopEndsTheTaskAndSpeechDuringATaskIsNotACommand() = testApplication {
        stt.behaviour = { com.saathi.backend.speech.SttResult("Ramesh ko WhatsApp par main aa raha hoon bhejo", "hi-IN") }
        setUp()
        session {
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next())
            assertIs<Reply>(next())
            val task = assertIs<TaskStarted>(next())
            val open = assertIs<ActionRequest>(next())

            // "haan" while a task runs answers the phone's confirm card: no new command, empty reply.
            stt.behaviour = { com.saathi.backend.speech.SttResult("हाँ", "hi-IN") }
            speak("u2", seconds = 1.0)
            assertIs<Transcript>(next())
            assertEquals("", assertIs<Reply>(next()).text)

            send(Frame.Text(encodeClient(StopTask(task.taskId))))
            assertEquals(TaskEnded(task.taskId, TaskOutcome.STOPPED), next())
            // A late result for the stopped task is ignored.
            answer(open, ActionResult("", ActionStatus.CANCELLED, ActionErrorCodes.TASK_STOPPED))
        }
    }

    @Test
    fun requestsTheRulesDontKnowGoToTheScreenAgent() = testApplication {
        stt.behaviour = { com.saathi.backend.speech.SttResult("Settings mein font bada karo", "hi-IN") }
        val model = object : com.saathi.backend.agent.AgentModel {
            override val modelId = "claude-haiku-5-5"
            override fun conversation(system: String, tools: List<com.saathi.backend.agent.ToolSpec>) =
                object : com.saathi.backend.agent.AgentConversation {
                    override val usage = com.saathi.backend.agent.AgentUsage()
                    private val finish = com.saathi.backend.agent.AgentTurn(
                        null,
                        com.saathi.backend.agent.ToolCall(
                            "t1", "finish",
                            kotlinx.serialization.json.buildJsonObject {
                                put("message", kotlinx.serialization.json.JsonPrimitive("फ़ॉन्ट बड़ा कर दिया।"))
                                put("success", kotlinx.serialization.json.JsonPrimitive(true))
                            },
                        ),
                    )
                    override suspend fun begin(userText: String) = finish
                    override suspend fun reply(toolUseId: String, result: String, isError: Boolean) = finish
                }
        }
        val agent = com.saathi.backend.agent.ScreenAgent(model, com.saathi.backend.agent.AppNotes(emptyMap()))
        application { module(auth, stt, RuleBasedBrain(), agent) }
        session {
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next())
            assertEquals("ठीक है, देखती हूँ।", assertIs<Reply>(next()).text)
            val task = assertIs<TaskStarted>(next())
            val read = assertIs<ActionRequest>(next())
            assertEquals(ReadScreen, read.action)
            answer(read, ActionResult("", ActionStatus.ERROR, ActionErrorCodes.NO_SCREEN_ACCESS))
            assertEquals("फ़ॉन्ट बड़ा कर दिया।", assertIs<Reply>(next()).text)
            assertEquals(TaskEnded(task.taskId, TaskOutcome.DONE), next())
        }
    }

    @Test
    fun strayShortWordsNeverStartAClaudeTask() = testApplication {
        val model = object : com.saathi.backend.agent.AgentModel {
            override val modelId = "claude-haiku-5-5"
            override fun conversation(system: String, tools: List<com.saathi.backend.agent.ToolSpec>) =
                error("no model call for a stray word")
        }
        application { module(auth, stt, RuleBasedBrain(), com.saathi.backend.agent.ScreenAgent(model, com.saathi.backend.agent.AppNotes(emptyMap()))) }
        session {
            for ((i, said) in listOf("हाँ", "रुको", "अच्छा").withIndex()) {
                stt.behaviour = { com.saathi.backend.speech.SttResult(said, "hi-IN") }
                speak("u$i", seconds = 1.0)
                assertIs<Transcript>(next())
                val reply = assertIs<Reply>(next())
                assertTrue(reply.text.isNotBlank())
                assertEquals(MayaState.IDLE, (receive() as StateChanged).state, "no task for \"$said\"")
            }
        }
    }

    @Test
    fun aFollowUpRightAfterATaskGoesToClaudeWithTheMemory() = testApplication {
        val begun = mutableListOf<String>()
        val model = object : com.saathi.backend.agent.AgentModel {
            override val modelId = "claude-haiku-5-5"
            override fun conversation(system: String, tools: List<com.saathi.backend.agent.ToolSpec>) =
                object : com.saathi.backend.agent.AgentConversation {
                    override val usage = com.saathi.backend.agent.AgentUsage()
                    override suspend fun begin(userText: String): com.saathi.backend.agent.AgentTurn {
                        begun += userText
                        return com.saathi.backend.agent.AgentTurn("फुल स्क्रीन कर दिया।", null)
                    }
                    override suspend fun reply(toolUseId: String, result: String, isError: Boolean) = error("unused")
                }
        }
        val agent = com.saathi.backend.agent.ScreenAgent(model, com.saathi.backend.agent.AppNotes(emptyMap()), appOpenMs = 0)
        application { module(auth, stt, RuleBasedBrain(), agent) }
        session {
            // 1. A YouTube request: the recipe (no Claude).
            stt.behaviour = { com.saathi.backend.speech.SttResult("YouTube par Hanuman Chalisa chalao", "hi-IN") }
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next()); assertIs<Reply>(next())
            val first = assertIs<TaskStarted>(next())
            send(Frame.Text(encodeClient(StopTask(first.taskId)))) // end it quickly
            while (next() !is TaskEnded) Unit

            // 2. "isko full screen karo": a follow-up, so Claude with the memory, not a new YouTube search.
            stt.behaviour = { com.saathi.backend.speech.SttResult("isko full screen karo", "hi-IN") }
            speak("u2", seconds = 1.0)
            // The stopped recipe's first action.request may still arrive after its task.ended (the phone refuses it).
            var heard = next()
            while (heard is ActionRequest) heard = next()
            assertIs<Transcript>(heard)
            assertEquals("ठीक है, देखती हूँ।", assertIs<Reply>(next()).text)
            assertIs<TaskStarted>(next())
            val read = assertIs<ActionRequest>(next())
            assertEquals(ReadScreen, read.action, "Claude looks at the screen; no YouTube search is started")
            answer(read, ActionResult("", ActionStatus.ERROR, ActionErrorCodes.NO_SCREEN_ACCESS))
            assertEquals("फुल स्क्रीन कर दिया।", assertIs<Reply>(next()).text)
            assertIs<TaskEnded>(next())
        }
        assertTrue(begun.single().contains("Hanuman Chalisa"), "the model is told what happened just before")
    }

    /** A screen agent that scrolls once, then finishes; records the tool results it got. */
    private fun scrollingAgent(results: MutableList<String>): com.saathi.backend.agent.ScreenAgent {
        fun turn(name: String, vararg args: Pair<String, Any>) = com.saathi.backend.agent.AgentTurn(
            null,
            com.saathi.backend.agent.ToolCall(
                "t-$name", name,
                kotlinx.serialization.json.JsonObject(args.associate { (k, v) -> k to kotlinx.serialization.json.JsonPrimitive(v.toString()) }),
            ),
        )
        val model = object : com.saathi.backend.agent.AgentModel {
            override val modelId = "claude-haiku-5-5"
            override fun conversation(system: String, tools: List<com.saathi.backend.agent.ToolSpec>) =
                object : com.saathi.backend.agent.AgentConversation {
                    override val usage = com.saathi.backend.agent.AgentUsage()
                    override suspend fun begin(userText: String) = turn("scroll", "direction" to "down", "note" to "नीचे देख रही हूँ")
                    override suspend fun reply(toolUseId: String, result: String, isError: Boolean): com.saathi.backend.agent.AgentTurn {
                        results += result
                        return turn("finish", "message" to "दूसरा वाला खोल दिया।", "success" to "true")
                    }
                }
        }
        return com.saathi.backend.agent.ScreenAgent(model, com.saathi.backend.agent.AppNotes(emptyMap()))
    }

    @Test
    fun speakingDuringAClaudeTaskChangesItsPlan() = testApplication {
        val results = mutableListOf<String>()
        application { module(auth, stt, RuleBasedBrain(), scrollingAgent(results)) }
        session {
            stt.behaviour = { com.saathi.backend.speech.SttResult("Settings mein font bada karo", "hi-IN") }
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next()); assertIs<Reply>(next())
            val task = assertIs<TaskStarted>(next())
            answer(assertIs<ActionRequest>(next()), ActionResult("", ActionStatus.ERROR, ActionErrorCodes.NO_SCREEN_ACCESS))
            assertIs<Reply>(next()) // the scroll's note
            val scroll = assertIs<ActionRequest>(next())

            // While the phone scrolls: "ruko, display wala kholo". Not a stop, not "busy": a change of plan.
            stt.behaviour = { com.saathi.backend.speech.SttResult("ruko, display wala kholo", "hi-IN") }
            speak("u2", seconds = 1.0)
            assertIs<Transcript>(next())
            assertEquals("ठीक है।", assertIs<Reply>(next()).text)

            answer(scroll, ActionResult("", ActionStatus.OK))
            answer(assertIs<ActionRequest>(next()), ActionResult("", ActionStatus.ERROR, ActionErrorCodes.NO_SCREEN_ACCESS))
            assertEquals("दूसरा वाला खोल दिया।", assertIs<Reply>(next()).text)
            assertEquals(TaskEnded(task.taskId, TaskOutcome.DONE), next())
        }
        assertTrue(results.single().contains("<user_request>ruko, display wala kholo</user_request>"), results.toString())
    }

    @Test
    fun aPlainRukoStillStopsAClaudeTask() = testApplication {
        application { module(auth, stt, RuleBasedBrain(), scrollingAgent(mutableListOf())) }
        session {
            stt.behaviour = { com.saathi.backend.speech.SttResult("Settings mein font bada karo", "hi-IN") }
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next()); assertIs<Reply>(next())
            val task = assertIs<TaskStarted>(next())
            answer(assertIs<ActionRequest>(next()), ActionResult("", ActionStatus.ERROR, ActionErrorCodes.NO_SCREEN_ACCESS))
            assertIs<Reply>(next())
            assertIs<ActionRequest>(next())

            stt.behaviour = { com.saathi.backend.speech.SttResult("ruko yaar", "hi-IN") }
            speak("u2", seconds = 1.0)
            assertIs<Transcript>(next())
            val after = listOf(next(), next())
            assertTrue(TaskEnded(task.taskId, TaskOutcome.STOPPED) in after, after.toString())
            assertTrue(after.any { it is Reply && it.text == "ठीक है, रोक दिया।" }, after.toString())
        }
    }

    @Test
    fun aNewRequestReplacesARunningRecipe() = testApplication {
        // Found on the tablet: while Maya scrolled, "ramesh ko call karo" only got "busy".
        stt.behaviour = { com.saathi.backend.speech.SttResult("scroll karte raho", "hi-IN") }
        setUp()
        session {
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next()); assertIs<Reply>(next())
            val task = assertIs<TaskStarted>(next())
            assertIs<ScrollScreen>(assertIs<ActionRequest>(next()).action)
            stt.behaviour = { com.saathi.backend.speech.SttResult("Ramesh ko call karo", "hi-IN") }
            speak("u2", seconds = 1.0)
            assertIs<Transcript>(next())
            assertEquals(TaskEnded(task.taskId, TaskOutcome.STOPPED), next())
            assertIs<Reply>(next())
            assertEquals(com.saathi.protocol.CallContact("Ramesh"), assertIs<ActionRequest>(next()).action)
        }
    }

    @Test
    fun volumeDuringARecipeGoesAlongsideIt() = testApplication {
        stt.behaviour = { com.saathi.backend.speech.SttResult("scroll karte raho", "hi-IN") }
        setUp()
        session {
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next()); assertIs<Reply>(next()); assertIs<TaskStarted>(next()); assertIs<ActionRequest>(next())
            stt.behaviour = { com.saathi.backend.speech.SttResult("awaaz badhao", "hi-IN") }
            speak("u2", seconds = 1.0)
            assertIs<Transcript>(next())
            assertIs<Reply>(next())
            // Straight after the transcript: the reply and the volume action, with no TaskEnded: the scrolling goes on.
            assertIs<com.saathi.protocol.MediaControl>(assertIs<ActionRequest>(next()).action)
        }
    }

    @Test
    fun aHalfHeardWordDuringARecipeIsBusy() = testApplication {
        stt.behaviour = { com.saathi.backend.speech.SttResult("scroll karte raho", "hi-IN") }
        setUp()
        session {
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next()); assertIs<Reply>(next()); assertIs<TaskStarted>(next()); assertIs<ActionRequest>(next())
            stt.behaviour = { com.saathi.backend.speech.SttResult("अच्छा", "hi-IN") }
            speak("u2", seconds = 1.0)
            assertIs<Transcript>(next())
            assertTrue(assertIs<Reply>(next()).text.startsWith("अभी एक काम चल रहा है"))
        }
    }

    @Test
    fun speakingDuringARecipeIsStillBusy() = testApplication {
        stt.behaviour = { com.saathi.backend.speech.SttResult("Ramesh ko WhatsApp par main aa raha hoon bhejo", "hi-IN") }
        setUp()
        session {
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next()); assertIs<Reply>(next()); assertIs<TaskStarted>(next()); assertIs<ActionRequest>(next())
            stt.behaviour = { com.saathi.backend.speech.SttResult("ruko, Suresh ko bhejo", "hi-IN") }
            speak("u2", seconds = 1.0)
            assertIs<Transcript>(next())
            // A recipe can't change its plan: "ruko" with anything stops it, as before.
            val after = listOf(next(), next())
            assertTrue(after.any { it is TaskEnded && it.outcome == TaskOutcome.STOPPED }, after.toString())
        }
    }

    @Test
    fun tooManyUtterancesInAMinuteAreNotSentToSpeechToText() = testApplication {
        stt.behaviour = { com.saathi.backend.speech.SttResult("नमस्ते", "hi-IN") }
        application { module(auth, stt, RuleBasedBrain(), limits = com.saathi.backend.session.SessionLimits(utterancesPerMinute = 2)) }
        session {
            repeat(2) { i ->
                speak("u$i", seconds = 1.0)
                assertIs<Transcript>(next()); assertIs<Reply>(next())
            }
            speak("u2", seconds = 1.0)
            val refused = assertIs<ServerError>(next())
            assertEquals(com.saathi.protocol.SessionErrorCodes.RATE_LIMITED, refused.code)
            assertEquals("u2", refused.utteranceId)
        }
        assertEquals(2, stt.calls.size, "the third was never paid for")
    }

    @Test
    fun tooManyClaudeTasksAreRefusedButRulesStillWork() = testApplication {
        var conversations = 0
        val model = object : com.saathi.backend.agent.AgentModel {
            override val modelId = "claude-haiku-5-5"
            override fun conversation(system: String, tools: List<com.saathi.backend.agent.ToolSpec>): com.saathi.backend.agent.AgentConversation {
                conversations++
                return object : com.saathi.backend.agent.AgentConversation {
                    override val usage = com.saathi.backend.agent.AgentUsage()
                    override suspend fun begin(userText: String) = com.saathi.backend.agent.AgentTurn("हो गया।", null)
                    override suspend fun reply(toolUseId: String, result: String, isError: Boolean) = error("unused")
                }
            }
        }
        val agent = com.saathi.backend.agent.ScreenAgent(model, com.saathi.backend.agent.AppNotes(emptyMap()))
        application { module(auth, stt, RuleBasedBrain(), agent, com.saathi.backend.session.SessionLimits(agentTasksPer10Minutes = 1)) }
        session {
            stt.behaviour = { com.saathi.backend.speech.SttResult("Settings mein font bada karo", "hi-IN") }
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next()); assertIs<Reply>(next()); assertIs<TaskStarted>(next())
            answer(assertIs<ActionRequest>(next()), ActionResult("", ActionStatus.ERROR, ActionErrorCodes.NO_SCREEN_ACCESS))
            assertIs<Reply>(next()); assertIs<TaskEnded>(next())

            stt.behaviour = { com.saathi.backend.speech.SttResult("Settings mein bluetooth band karo", "hi-IN") }
            speak("u2", seconds = 1.0)
            assertIs<Transcript>(next())
            assertEquals("अभी बहुत सारे काम हो गए। थोड़ी देर बाद फिर कहिए।", assertIs<Reply>(next()).text)

            // Free commands still work: the rules open WhatsApp, no Claude.
            stt.behaviour = { com.saathi.backend.speech.SttResult("व्हाट्सऐप खोलो", "hi-IN") }
            speak("u3", seconds = 1.0)
            assertIs<Transcript>(next(), "no task was started in between")
            assertIs<Reply>(next())
            assertIs<ActionRequest>(next())
        }
        assertEquals(1, conversations)
    }

    @Test
    fun aNewSessionOfTheSameUserClosesTheOldOne() = testApplication {
        setUp()
        session {
            val first = this
            this@testApplication.session {
                val told = assertIs<ServerError>(first.receive())
                assertEquals(com.saathi.protocol.SessionErrorCodes.SESSION_REPLACED, told.code)
                // The new one works.
                speak("u1", seconds = 1.0)
                assertIs<Transcript>(next())
            }
        }
    }

    @Test
    fun aWebsiteRequestReachesTheScreenAgentNotOpenApp() = testApplication {
        val begun = mutableListOf<String>()
        val model = object : com.saathi.backend.agent.AgentModel {
            override val modelId = "claude-haiku-5-5"
            override fun conversation(system: String, tools: List<com.saathi.backend.agent.ToolSpec>) =
                object : com.saathi.backend.agent.AgentConversation {
                    override val usage = com.saathi.backend.agent.AgentUsage()
                    override suspend fun begin(userText: String): com.saathi.backend.agent.AgentTurn {
                        begun += userText
                        return com.saathi.backend.agent.AgentTurn("स्पेसएक्स की वेबसाइट खुल गई।", null)
                    }
                    override suspend fun reply(toolUseId: String, result: String, isError: Boolean) = error("unused")
                }
        }
        val agent = com.saathi.backend.agent.ScreenAgent(model, com.saathi.backend.agent.AppNotes(emptyMap()))
        // As in production: the brain knows the agent is there.
        application { module(auth, stt, RuleBasedBrain(agentAvailable = true), agent) }
        session {
            stt.behaviour = { com.saathi.backend.speech.SttResult("spacex ki website kholo", "hi-IN") }
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next())
            assertEquals("ठीक है, देखती हूँ।", assertIs<Reply>(next()).text)
            assertIs<TaskStarted>(next())
            val read = assertIs<ActionRequest>(next())
            assertEquals(ReadScreen, read.action, "the agent looks at the screen; no OpenApp(\"Spacex Ki Website\")")
            answer(read, ActionResult("", ActionStatus.ERROR, ActionErrorCodes.NO_SCREEN_ACCESS))
            assertIs<Reply>(next()); assertIs<TaskEnded>(next())
        }
        assertTrue(begun.single().contains("spacex ki website kholo"))
    }

    private val kamla = UserRecord(UUID.randomUUID(), "kamla2@example.com", "x", "Kamla")
    /** An access token for [user] that runs out in [seconds]. */
    private fun shortToken(user: UserRecord = kamla, seconds: Long = 2) =
        com.saathi.backend.auth.TokenService(testJwtConfig.copy(accessTtlSeconds = seconds)).issue(user)

    /** Reads until the server closes; returns its close code. */
    private suspend fun DefaultClientWebSocketSession.closedWith(): Short? {
        kotlinx.coroutines.withTimeout(8_000) { for (frame in incoming) Unit }
        return closeReason.await()?.code
    }

    @Test
    fun aSessionClosesWhenItsTokenExpires() = testApplication {
        setUp()
        val started = System.currentTimeMillis()
        session(token = shortToken().accessToken) {
            assertEquals(com.saathi.protocol.SessionCloseCodes.TOKEN_EXPIRED, closedWith(), "a leaked or old token can't keep a session forever")
        }
        assertTrue(System.currentTimeMillis() - started < 6_000)
    }

    @Test
    fun aFreshTokenSentInTimeKeepsTheSessionOpen() = testApplication {
        stt.behaviour = { com.saathi.backend.speech.SttResult("नमस्ते", "hi-IN") }
        setUp()
        session(token = shortToken().accessToken) {
            val fresh = shortToken(seconds = 3600).accessToken
            send(Frame.Text(encodeClient(com.saathi.protocol.Reauth(fresh))))
            kotlinx.coroutines.delay(3_500) // past the first token's expiry
            speak("u1", seconds = 1.0)
            assertIs<Transcript>(next(), "still open: a task in progress is not cut off")
        }
    }

    @Test
    fun aTokenOfAnotherUserOrARefreshTokenDoesNotExtendTheSession() = testApplication {
        setUp()
        session(token = shortToken().accessToken) {
            val someoneElse = shortToken(UserRecord(UUID.randomUUID(), "ramesh@example.com", "x", null), seconds = 3600).accessToken
            val refresh = shortToken(seconds = 3600).refreshToken
            send(Frame.Text(encodeClient(com.saathi.protocol.Reauth(someoneElse))))
            send(Frame.Text(encodeClient(com.saathi.protocol.Reauth(refresh))))
            send(Frame.Text(encodeClient(com.saathi.protocol.Reauth("not-a-token"))))
            assertEquals(com.saathi.protocol.SessionCloseCodes.TOKEN_EXPIRED, closedWith())
        }
    }

    @Test
    fun mayaSpeaksHerReplyAndAnswersTheConfirmLine() = testApplication {
        val tts = object : com.saathi.backend.speech.TtsProvider {
            val said = mutableListOf<String>()
            override suspend fun synthesize(text: String, language: String): com.saathi.backend.speech.TtsAudio {
                said += text
                return com.saathi.backend.speech.TtsAudio(ByteArray(20_000), 22_050)
            }
        }
        application { module(auth, stt, RuleBasedBrain(), tts = tts) }
        session {
            speak("u1", seconds = 1.5)
            var reply: String? = null
            var say: com.saathi.protocol.Say? = null
            var audioBytes = 0
            while (true) {
                val frame = incoming.receive()
                if (frame is Frame.Binary) {
                    val audio = AudioFrame.decode(frame.readBytes())
                    assertEquals(AudioFrame.Kind.TTS, audio.kind)
                    audioBytes += audio.payload.size
                    continue
                }
                when (val m = decodeServer((frame as Frame.Text).readText())) {
                    is Reply -> reply = m.text
                    is com.saathi.protocol.Say -> say = m
                    is com.saathi.protocol.SayEnd -> break
                    else -> Unit
                }
            }
            assertEquals(reply, say?.text, "the line shown is the line spoken")
            assertEquals(20_000, audioBytes)

            // The phone's own confirm question, in the same voice.
            send(Frame.Text(encodeClient(com.saathi.protocol.SayThis("c1", "व्हाट्सऐप में Send दबाऊँ?"))))
            var ended = false
            while (!ended) {
                val frame = incoming.receive()
                if (frame is Frame.Text) {
                    val m = decodeServer(frame.readText())
                    if (m is com.saathi.protocol.SayEnd) { assertEquals("c1", m.sayId); ended = true }
                }
            }
            assertTrue("व्हाट्सऐप में Send दबाऊँ?" in tts.said)
        }
    }

    @Test
    fun mayaAnswersInTheLanguageTheUserSpoke() = testApplication {
        val translator = object : com.saathi.backend.speech.Translator {
            val asked = mutableListOf<Triple<String, String, String>>()
            override suspend fun translate(text: String, from: String, to: String): String {
                asked += Triple(text, from, to)
                return "[$to] $text"
            }
        }
        stt.behaviour = { com.saathi.backend.speech.SttResult("व्हॉट्सॲप उघड ना", "mr-IN") }
        application { module(auth, stt, RuleBasedBrain(), translator = translator) }
        session {
            speak("u1", seconds = 1.5)
            var reply: Reply? = null
            while (reply == null) reply = receive() as? Reply
            assertEquals("mr-IN", reply.language)
            assertTrue(reply.text.startsWith("[mr-IN] "), reply.text)
            assertEquals("hi-IN", translator.asked.first().second)

            // A word or two can't tell the language: Maya goes on in Marathi.
            stt.behaviour = { com.saathi.backend.speech.SttResult("ok", "en-IN") }
            speak("u2", seconds = 1.5)
            // The phone's own line, written in Hindi, is said in the user's language.
            send(Frame.Text(encodeClient(com.saathi.protocol.SayThis("c1", "हाँ या ना बोलिए।"))))
            while (true) {
                val frame = incoming.receive() as? Frame.Text ?: continue
                if ((decodeServer(frame.readText()) as? com.saathi.protocol.SayEnd)?.sayId == "c1") break
            }
            assertTrue(translator.asked.any { it.first == "हाँ या ना बोलिए।" && it.third == "mr-IN" })
        }
    }

    @Test
    fun hindiNeedsNoTranslation() = testApplication {
        val translator = object : com.saathi.backend.speech.Translator {
            var calls = 0
            override suspend fun translate(text: String, from: String, to: String): String { calls++; return text }
        }
        application { module(auth, stt, RuleBasedBrain(), translator = translator) }
        session {
            speak("u1", seconds = 1.5)
            var reply: Reply? = null
            while (reply == null) reply = receive() as? Reply
            assertEquals("hi-IN", reply.language)
            assertEquals(0, translator.calls)
        }
    }
}
