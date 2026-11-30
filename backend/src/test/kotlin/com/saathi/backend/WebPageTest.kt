package com.saathi.backend

import com.saathi.backend.brain.RuleBasedBrain
import com.saathi.backend.speech.UnconfiguredSttProvider
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The page at `/` and its "Try Maya" box, with no keys set (as the judges start it). */
class WebPageTest {

    private fun app(block: suspend io.ktor.server.testing.ApplicationTestBuilder.() -> Unit) = testApplication {
        application { module(testAuthService(), UnconfiguredSttProvider, RuleBasedBrain()) }
        block()
    }

    @Test
    fun rootShowsSaathiNotADefaultPage() = app {
        val page = client.get("/")
        assertEquals(HttpStatusCode.OK, page.status)
        assertTrue(page.bodyAsText().contains("Try Maya"))
    }

    @Test
    fun statusSaysWhichKeysAreMissing() = app {
        val body = client.get("/api/status").bodyAsText()
        assertTrue(body.contains("\"speechToText\":false") && body.contains("\"screenAgent\":false"), body)
    }

    @Test
    fun tryMayaWorksWithoutKeys() = app {
        val youtube = client.post("/api/try") {
            contentType(ContentType.Application.Json)
            setBody("""{"text":"YouTube pe Hanuman Chalisa chalao"}""")
        }.bodyAsText()
        assertTrue(youtube.contains("youtube_search"), youtube)

        val scroll = client.post("/api/try") {
            contentType(ContentType.Application.Json)
            setBody("""{"text":"neeche scroll karo"}""")
        }.bodyAsText()
        assertTrue(scroll.contains("\"layer\":\"instant\""), scroll)

        val unknown = client.post("/api/try") {
            contentType(ContentType.Application.Json)
            setBody("""{"text":"spacex.com pe pehli internship padh ke batao"}""")
        }.bodyAsText()
        assertTrue(unknown.contains("Key not set"), unknown)
    }

    @Test
    fun emptyOrHugeRequestsAreRefused() = app {
        val empty = client.post("/api/try") { contentType(ContentType.Application.Json); setBody("""{"text":"  "}""") }
        assertEquals(HttpStatusCode.BadRequest, empty.status)
        val huge = client.post("/api/try") { contentType(ContentType.Application.Json); setBody("""{"text":"${"a".repeat(400)}"}""") }
        assertEquals(HttpStatusCode.BadRequest, huge.status)
    }
}
