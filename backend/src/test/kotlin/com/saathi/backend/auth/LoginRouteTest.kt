package com.saathi.backend.auth

import com.saathi.backend.FakeStt
import com.saathi.backend.brain.RuleBasedBrain
import com.saathi.backend.InMemoryUserRepository
import com.saathi.backend.LOGIN_ATTEMPTS_PER_MINUTE
import com.saathi.backend.module
import com.saathi.backend.testAuthService
import com.saathi.backend.testHasher
import com.saathi.protocol.ApiError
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
import kotlin.test.assertTrue

class LoginRouteTest {

    private val users = InMemoryUserRepository().apply {
        create("kamla@example.com", testHasher.hash("sahi-password".toCharArray()), "Kamla")
    }

    private fun ApplicationTestBuilder.setUp() = application { module(testAuthService(users), FakeStt(), RuleBasedBrain()) }

    private suspend fun ApplicationTestBuilder.login(body: String): HttpResponse =
        client.post("/v1/auth/login") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private fun credentials(email: String, password: String) =
        """{"email":${Json.encodeToString(email)},"password":${Json.encodeToString(password)}}"""

    @Test
    fun correctCredentialsReturnBothTokens() = testApplication {
        setUp()
        val response = login(credentials("kamla@example.com", "sahi-password"))
        assertEquals(HttpStatusCode.OK, response.status)
        val body = Json.decodeFromString<LoginResponse>(response.bodyAsText())
        assertEquals("kamla@example.com", body.user.email)
        assertEquals("Kamla", body.user.displayName)
        assertTrue(body.accessToken.count { it == '.' } == 2, "access token is a JWT")
        assertTrue(body.refreshToken.count { it == '.' } == 2, "refresh token is a JWT")
        assertEquals(3600L, body.accessTokenExpiresAt - (body.refreshTokenExpiresAt - 90L * 24 * 3600))
    }

    @Test
    fun emailIsCaseAndWhitespaceInsensitive() = testApplication {
        setUp()
        assertEquals(HttpStatusCode.OK, login(credentials("  Kamla@Example.COM ", "sahi-password")).status)
    }

    @Test
    fun wrongPasswordAndUnknownEmailLookTheSame() = testApplication {
        setUp()
        val wrongPassword = login(credentials("kamla@example.com", "galat-password"))
        val unknownEmail = login(credentials("nobody@example.com", "sahi-password"))
        for (response in listOf(wrongPassword, unknownEmail)) {
            assertEquals(HttpStatusCode.Unauthorized, response.status)
            assertEquals("invalid_credentials", Json.decodeFromString<ApiError>(response.bodyAsText()).error)
        }
        assertEquals(wrongPassword.bodyAsText(), unknownEmail.bodyAsText())
    }

    @Test
    fun badRequestsAreRejected() = testApplication {
        setUp()
        for (body in listOf("not json", "{}", credentials("", "x"), credentials("kamla@example.com", ""))) {
            val response = login(body)
            assertEquals(HttpStatusCode.BadRequest, response.status, "body: $body")
            assertEquals("invalid_request", Json.decodeFromString<ApiError>(response.bodyAsText()).error)
        }
    }

    @Test
    fun repeatedAttemptsAreRateLimited() = testApplication {
        setUp()
        repeat(LOGIN_ATTEMPTS_PER_MINUTE) {
            assertEquals(HttpStatusCode.Unauthorized, login(credentials("kamla@example.com", "galat")).status)
        }
        assertEquals(HttpStatusCode.TooManyRequests, login(credentials("kamla@example.com", "sahi-password")).status)
    }
}
