package com.saathi.backend.auth

import com.saathi.backend.FakeStt
import com.saathi.backend.brain.RuleBasedBrain
import com.saathi.backend.InMemoryUserRepository
import com.saathi.backend.module
import com.saathi.backend.testAuthService
import com.saathi.backend.testHasher
import com.saathi.protocol.ApiError
import com.saathi.protocol.ApiErrorCodes
import com.saathi.protocol.LoginResponse
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class RefreshRouteTest {

    private val users = InMemoryUserRepository().apply {
        create("kamla@example.com", testHasher.hash("sahi-password".toCharArray()), "Kamla")
    }

    private fun ApplicationTestBuilder.setUp() = application { module(testAuthService(users), FakeStt(), RuleBasedBrain()) }

    private suspend fun ApplicationTestBuilder.login(): LoginResponse {
        val response = client.post("/v1/auth/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"email":"kamla@example.com","password":"sahi-password"}""")
        }
        return Json.decodeFromString(response.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.refresh(body: String): HttpResponse =
        client.post("/v1/auth/refresh") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private fun tokenBody(token: String) = """{"refreshToken":${Json.encodeToString(token)}}"""

    @Test
    fun validRefreshTokenReturnsNewPair() = testApplication {
        setUp()
        val first = login()
        val response = refresh(tokenBody(first.refreshToken))
        assertEquals(HttpStatusCode.OK, response.status)
        val second = Json.decodeFromString<LoginResponse>(response.bodyAsText())
        assertEquals(first.user, second.user)
        assertNotEquals(first.refreshToken, second.refreshToken, "a new refresh token (new jti) is issued")
    }

    @Test
    fun accessTokenIsNotAcceptedAsRefreshToken() = testApplication {
        setUp()
        val response = refresh(tokenBody(login().accessToken))
        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertEquals(ApiErrorCodes.INVALID_REFRESH_TOKEN, Json.decodeFromString<ApiError>(response.bodyAsText()).error)
    }

    @Test
    fun garbageAndMissingTokensAreRejected() = testApplication {
        setUp()
        assertEquals(HttpStatusCode.Unauthorized, refresh(tokenBody("not.a.jwt")).status)
        assertEquals(HttpStatusCode.BadRequest, refresh(tokenBody("")).status)
        assertEquals(HttpStatusCode.BadRequest, refresh("{}").status)
        assertEquals(HttpStatusCode.BadRequest, refresh(tokenBody("x".repeat(5000))).status)
    }

    @Test
    fun refreshFailsOnceTheUserIsDeleted() = testApplication {
        setUp()
        val tokens = login()
        users.delete("kamla@example.com")
        assertEquals(HttpStatusCode.Unauthorized, refresh(tokenBody(tokens.refreshToken)).status)
    }
}
