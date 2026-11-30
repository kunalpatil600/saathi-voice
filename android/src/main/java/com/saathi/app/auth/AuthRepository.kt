package com.saathi.app.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the login screen needs; a fake implements it in tests. */
fun interface LoginGateway {
    suspend fun login(email: String, password: String): LoginOutcome
}

/** A usable access token, or why there is none right now. */
sealed interface AccessTokenResult {
    data class Valid(val token: String) : AccessTokenResult
    /** The session ended (refresh token expired or rejected). The app is back on the login screen. */
    data object SignedOut : AccessTokenResult
    /** The token needs refreshing but the server can't be reached. */
    data object NoInternet : AccessTokenResult
    data object ServerProblem : AccessTokenResult
}

/** What the voice connection needs; a fake implements it in tests. */
fun interface AccessTokenProvider {
    /**
     * Returns a valid access token, refreshing it when it is about to expire.
     * Pass [rejected] when the server refused that token, to force a refresh.
     */
    suspend fun accessToken(rejected: String?): AccessTokenResult
}

/**
 * Owns the signed-in state. The UI shows the login screen while [session] is null.
 * On a successful login the session is saved encrypted and [session] updates.
 * Access tokens last one hour; [accessToken] refreshes them silently with the 90-day refresh token.
 */
class AuthRepository(
    private val api: AuthBackend,
    private val store: SessionStore,
    private val nowEpochSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) : LoginGateway, AccessTokenProvider {

    private val _session = MutableStateFlow(
        store.load()?.takeUnless { it.isRefreshExpired(nowEpochSeconds()) },
    )
    val session: StateFlow<AuthSession?> = _session.asStateFlow()

    /** One refresh at a time, so parallel callers don't each spend the refresh token. */
    private val refreshLock = Mutex()

    override suspend fun login(email: String, password: String): LoginOutcome {
        val outcome = api.login(email, password)
        if (outcome is LoginOutcome.Success) {
            val session = AuthSession.from(outcome.response)
            store.save(session)
            _session.value = session
        }
        return outcome
    }

    override suspend fun accessToken(rejected: String?): AccessTokenResult = refreshLock.withLock {
        val current = _session.value ?: return AccessTokenResult.SignedOut
        val now = nowEpochSeconds()
        val stillGood = current.accessTokenExpiresAt - now > EXPIRY_MARGIN_SECONDS
        // Someone else may already have refreshed after the server rejected the old token.
        if (stillGood && current.accessToken != rejected) return AccessTokenResult.Valid(current.accessToken)
        if (current.isRefreshExpired(now)) {
            logout()
            return AccessTokenResult.SignedOut
        }
        when (val outcome = api.refresh(current.refreshToken)) {
            is RefreshOutcome.Success -> {
                val renewed = AuthSession.from(outcome.response)
                store.save(renewed)
                _session.value = renewed
                AccessTokenResult.Valid(renewed.accessToken)
            }
            RefreshOutcome.Rejected -> {
                logout()
                AccessTokenResult.SignedOut
            }
            RefreshOutcome.NoInternet -> AccessTokenResult.NoInternet
            RefreshOutcome.ServerProblem -> AccessTokenResult.ServerProblem
        }
    }

    /** Local sign-out. (A server-side logout endpoint comes with refresh-token revocation.) */
    fun logout() {
        store.clear()
        _session.value = null
    }

    private companion object {
        /** Refresh a little before expiry, so a token never runs out mid-request or on a skewed clock. */
        const val EXPIRY_MARGIN_SECONDS = 120L
    }
}
