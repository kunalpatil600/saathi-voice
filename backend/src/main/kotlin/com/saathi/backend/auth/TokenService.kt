package com.saathi.backend.auth

import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import com.saathi.backend.JwtConfig
import java.time.Clock
import java.time.Instant
import java.util.Date
import java.util.UUID

data class IssuedTokens(
    val accessToken: String,
    val accessExpiresAt: Instant,
    val refreshToken: String,
    val refreshExpiresAt: Instant,
)

/**
 * Issues the two JWTs returned at login:
 *  - access token: 1 hour, signed with the access secret, claim `typ=access`
 *  - refresh token: 90 days, signed with the refresh secret, claim `typ=refresh` and a unique `jti`
 *    (the `jti` lets us add a revocation list later without changing the token format)
 */
class TokenService(
    private val config: JwtConfig,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val accessAlgorithm = Algorithm.HMAC256(config.accessSecret)
    private val refreshAlgorithm = Algorithm.HMAC256(config.refreshSecret)

    fun issue(user: UserRecord): IssuedTokens {
        // JWT times have one-second resolution; truncate so the returned expiry equals the `exp` claim.
        val now = Instant.ofEpochSecond(clock.instant().epochSecond)
        val accessExpiresAt = now.plusSeconds(config.accessTtlSeconds)
        val refreshExpiresAt = now.plusSeconds(config.refreshTtlSeconds)

        val accessToken = JWT.create()
            .withIssuer(config.issuer)
            .withAudience(config.audience)
            .withSubject(user.id.toString())
            .withClaim(CLAIM_TYPE, TYPE_ACCESS)
            .withIssuedAt(Date.from(now))
            .withExpiresAt(Date.from(accessExpiresAt))
            .sign(accessAlgorithm)

        val refreshToken = JWT.create()
            .withIssuer(config.issuer)
            .withAudience(config.audience)
            .withSubject(user.id.toString())
            .withJWTId(UUID.randomUUID().toString())
            .withClaim(CLAIM_TYPE, TYPE_REFRESH)
            .withIssuedAt(Date.from(now))
            .withExpiresAt(Date.from(refreshExpiresAt))
            .sign(refreshAlgorithm)

        return IssuedTokens(accessToken, accessExpiresAt, refreshToken, refreshExpiresAt)
    }

    /** Verifier for access tokens, for the Ktor JWT authentication plugin on protected routes. */
    fun accessVerifier(): JWTVerifier = verifier(accessAlgorithm, TYPE_ACCESS)

    /** Verifier for refresh tokens, for the upcoming `/v1/auth/refresh` endpoint. */
    fun refreshVerifier(): JWTVerifier = verifier(refreshAlgorithm, TYPE_REFRESH)

    private fun verifier(algorithm: Algorithm, type: String): JWTVerifier =
        (
            JWT.require(algorithm)
                .withIssuer(config.issuer)
                .withAudience(config.audience)
                .withClaim(CLAIM_TYPE, type) as JWTVerifier.BaseVerification
            ).build(clock)

    companion object {
        const val CLAIM_TYPE = "typ"
        const val TYPE_ACCESS = "access"
        const val TYPE_REFRESH = "refresh"
    }
}
