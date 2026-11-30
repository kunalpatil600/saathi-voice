package com.saathi.backend.auth

import com.auth0.jwt.exceptions.JWTVerificationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

sealed interface LoginResult {
    data class Success(val user: UserRecord, val tokens: IssuedTokens) : LoginResult
    /** Unknown email or wrong password. Deliberately one case, so callers can't tell them apart. */
    data object InvalidCredentials : LoginResult
}

sealed interface RefreshResult {
    data class Success(val user: UserRecord, val tokens: IssuedTokens) : RefreshResult
    /** Expired, malformed, wrong signature or type, or the user was deleted. The app must log in again. */
    data object Invalid : RefreshResult
}

class AuthService(
    private val users: UserRepository,
    private val hasher: PasswordHasher,
    val tokens: TokenService,
    /** Argon2 is CPU- and memory-heavy (64 MiB per hash): cap how many run at once. */
    private val hashDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(4),
) {
    // Verified against when the email is unknown, so both failure cases take the same time
    // and response timing doesn't reveal which emails have accounts.
    private val dummyHash: String = hasher.hash("saathi-timing-equaliser".toCharArray())

    private val refreshVerifier = tokens.refreshVerifier()

    suspend fun login(email: String, password: String): LoginResult {
        val user = withContext(Dispatchers.IO) { users.findByEmail(normalizeEmail(email)) }
        val passwordMatches = withContext(hashDispatcher) {
            hasher.verify(user?.passwordHash ?: dummyHash, password.toCharArray())
        }
        return if (user != null && passwordMatches) {
            LoginResult.Success(user, tokens.issue(user))
        } else {
            LoginResult.InvalidCredentials
        }
    }

    /**
     * Exchanges a valid refresh token for a new access token and a new refresh token.
     * Stateless for now: the old refresh token stays valid until it expires (no revocation list yet).
     */
    suspend fun refresh(refreshToken: String): RefreshResult {
        val subject = try {
            refreshVerifier.verify(refreshToken).subject
        } catch (_: JWTVerificationException) {
            return RefreshResult.Invalid
        }
        val userId = subject?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return RefreshResult.Invalid
        val user = withContext(Dispatchers.IO) { users.findById(userId) } ?: return RefreshResult.Invalid
        return RefreshResult.Success(user, tokens.issue(user))
    }
}
