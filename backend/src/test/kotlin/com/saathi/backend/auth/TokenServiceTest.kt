package com.saathi.backend.auth

import com.auth0.jwt.exceptions.JWTVerificationException
import com.saathi.backend.testJwtConfig
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class TokenServiceTest {

    private val now = Instant.parse("2026-11-27T10:00:00Z")
    private val service = serviceAt(now)
    private val user = UserRecord(UUID.randomUUID(), "kamla@example.com", "hash", "Kamla")

    private fun serviceAt(instant: Instant) = TokenService(testJwtConfig, Clock.fixed(instant, ZoneOffset.UTC))

    @Test
    fun accessTokenLastsOneHour() {
        val tokens = service.issue(user)
        assertEquals(now.plusSeconds(3600), tokens.accessExpiresAt)
        val decoded = service.accessVerifier().verify(tokens.accessToken)
        assertEquals(user.id.toString(), decoded.subject)
        assertEquals("access", decoded.getClaim("typ").asString())
        assertEquals(tokens.accessExpiresAt, decoded.expiresAtAsInstant)
    }

    @Test
    fun refreshTokenLastsNinetyDays() {
        val tokens = service.issue(user)
        assertEquals(now.plusSeconds(90L * 24 * 3600), tokens.refreshExpiresAt)
        val decoded = service.refreshVerifier().verify(tokens.refreshToken)
        assertEquals(user.id.toString(), decoded.subject)
        assertEquals("refresh", decoded.getClaim("typ").asString())
        assertNotNull(decoded.id)
    }

    @Test
    fun tokensAreNotInterchangeable() {
        val tokens = service.issue(user)
        assertFailsWith<JWTVerificationException> { service.accessVerifier().verify(tokens.refreshToken) }
        assertFailsWith<JWTVerificationException> { service.refreshVerifier().verify(tokens.accessToken) }
    }

    @Test
    fun expiredTokensAreRejected() {
        val tokens = service.issue(user)
        assertFailsWith<JWTVerificationException> {
            serviceAt(now.plusSeconds(3601)).accessVerifier().verify(tokens.accessToken)
        }
        assertFailsWith<JWTVerificationException> {
            serviceAt(now.plusSeconds(90L * 24 * 3600 + 1)).refreshVerifier().verify(tokens.refreshToken)
        }
    }
}
