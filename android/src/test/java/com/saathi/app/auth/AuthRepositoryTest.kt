package com.saathi.app.auth

import com.saathi.protocol.LoginResponse
import com.saathi.protocol.UserDto
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AuthRepositoryTest {

    private var now = 1_000_000L

    private class MemoryStore(var saved: AuthSession? = null) : SessionStore {
        override fun save(session: AuthSession) { saved = session }
        override fun load() = saved
        override fun clear() { saved = null }
    }

    private inner class FakeBackend : AuthBackend {
        var refreshCalls = 0
        var refreshOutcome: () -> RefreshOutcome = {
            RefreshOutcome.Success(response("access-${refreshCalls}", now + 3600, "refresh-${refreshCalls}"))
        }
        override suspend fun login(email: String, password: String): LoginOutcome =
            LoginOutcome.Success(response("access-0", now + 3600, "refresh-0"))
        override suspend fun refresh(refreshToken: String): RefreshOutcome {
            refreshCalls++
            return refreshOutcome()
        }
    }

    private fun response(access: String, accessExp: Long, refresh: String) =
        LoginResponse(access, accessExp, refresh, now + 90L * 86_400, UserDto("id", "kamla@example.com", "Kamla"))

    private val backend = FakeBackend()
    private val store = MemoryStore()
    private val repo = AuthRepository(backend, store) { now }

    @Test
    fun freshTokenIsReturnedWithoutRefreshing() = runTest {
        repo.login("kamla@example.com", "pw")
        assertEquals(AccessTokenResult.Valid("access-0"), repo.accessToken(rejected = null))
        assertEquals(0, backend.refreshCalls)
    }

    @Test
    fun nearlyExpiredTokenIsRefreshedAndSaved() = runTest {
        repo.login("kamla@example.com", "pw")
        now += 3600 - 60
        assertEquals(AccessTokenResult.Valid("access-1"), repo.accessToken(rejected = null))
        assertEquals("refresh-1", store.saved?.refreshToken)
        assertEquals("access-1", repo.session.value?.accessToken)
    }

    @Test
    fun rejectedTokenForcesOneRefreshEvenWhenCallersRace() = runTest {
        repo.login("kamla@example.com", "pw")
        val results = List(3) { async { repo.accessToken(rejected = "access-0") } }.awaitAll()
        assertEquals(1, backend.refreshCalls)
        results.forEach { assertEquals(AccessTokenResult.Valid("access-1"), it) }
    }

    @Test
    fun rejectedRefreshSignsOut() = runTest {
        repo.login("kamla@example.com", "pw")
        backend.refreshOutcome = { RefreshOutcome.Rejected }
        now += 4000
        assertEquals(AccessTokenResult.SignedOut, repo.accessToken(rejected = null))
        assertNull(repo.session.value)
        assertNull(store.saved)
    }

    @Test
    fun offlineRefreshKeepsTheSession() = runTest {
        repo.login("kamla@example.com", "pw")
        backend.refreshOutcome = { RefreshOutcome.NoInternet }
        now += 4000
        assertEquals(AccessTokenResult.NoInternet, repo.accessToken(rejected = null))
        assertEquals("access-0", repo.session.value?.accessToken)
    }

    @Test
    fun expiredRefreshTokenSignsOutWithoutCallingServer() = runTest {
        repo.login("kamla@example.com", "pw")
        now += 91L * 86_400
        assertEquals(AccessTokenResult.SignedOut, repo.accessToken(rejected = null))
        assertEquals(0, backend.refreshCalls)
    }
}
