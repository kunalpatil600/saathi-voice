package com.saathi.backend

import com.saathi.backend.auth.Argon2idPasswordHasher
import com.saathi.backend.auth.AuthService
import com.saathi.backend.auth.TokenService
import com.saathi.backend.auth.UserRecord
import com.saathi.backend.auth.UserRepository
import com.saathi.backend.speech.SttProvider
import com.saathi.backend.speech.SttResult
import java.time.Clock
import java.util.UUID

/** Cheap Argon2id parameters so tests stay fast. Production uses [Argon2idPasswordHasher] defaults. */
val testHasher = Argon2idPasswordHasher(iterations = 1, memoryKiB = 1024, parallelism = 1)

val testJwtConfig = JwtConfig(
    accessSecret = "test-access-secret-0123456789-abcdefghijklmnop",
    refreshSecret = "test-refresh-secret-0123456789-abcdefghijklmno",
)

class InMemoryUserRepository : UserRepository {
    private val users = mutableMapOf<String, UserRecord>()

    override fun findByEmail(email: String): UserRecord? = users[email]

    override fun findById(id: UUID): UserRecord? = users.values.firstOrNull { it.id == id }

    fun delete(email: String) {
        users.remove(email)
    }

    override fun create(email: String, passwordHash: String, displayName: String?): UUID {
        val id = UUID.randomUUID()
        users[email] = UserRecord(id, email, passwordHash, displayName)
        return id
    }
}

fun testAuthService(
    users: UserRepository = InMemoryUserRepository(),
    clock: Clock = Clock.systemUTC(),
) = AuthService(users, testHasher, TokenService(testJwtConfig, clock))

/** Scripted STT: returns [result] or runs [behaviour]; records what it was given. */
class FakeStt(var behaviour: suspend (ByteArray) -> SttResult = { SttResult("व्हाट्सऐप खोलो", "hi-IN") }) : SttProvider {
    val calls = mutableListOf<Pair<Int, String?>>() // (audio bytes, language hint)

    override suspend fun transcribe(pcm16: ByteArray, sampleRateHz: Int, languageHint: String?): SttResult {
        calls += pcm16.size to languageHint
        return behaviour(pcm16)
    }
}
