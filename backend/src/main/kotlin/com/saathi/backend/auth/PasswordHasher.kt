package com.saathi.backend.auth

import de.mkammerer.argon2.Argon2Factory

interface PasswordHasher {
    /** Returns an encoded hash (PHC string) that includes the salt and parameters. */
    fun hash(password: CharArray): String

    /** Constant-time check of [password] against an encoded hash. Returns false for malformed hashes. */
    fun verify(encodedHash: String, password: CharArray): Boolean
}

/**
 * Argon2id via the native reference implementation (argon2-jvm).
 *
 * Hashes are standard PHC strings (`$argon2id$v=19$m=65536,t=3,p=1$<salt>$<hash>`), so hashes made by
 * other tools that use the reference implementation (e.g. Python `argon2-cffi`, the `argon2` CLI)
 * verify here too. Parameters are read from the stored hash, so they can be raised later without
 * breaking existing users.
 */
class Argon2idPasswordHasher(
    private val iterations: Int = 3,
    private val memoryKiB: Int = 64 * 1024,
    private val parallelism: Int = 1,
) : PasswordHasher {

    private val argon2 = Argon2Factory.create(Argon2Factory.Argon2Types.ARGON2id, SALT_BYTES, HASH_BYTES)

    override fun hash(password: CharArray): String =
        try {
            argon2.hash(iterations, memoryKiB, parallelism, password)
        } finally {
            argon2.wipeArray(password)
        }

    override fun verify(encodedHash: String, password: CharArray): Boolean =
        try {
            argon2.verify(encodedHash, password)
        } catch (_: Exception) {
            false // malformed hash in the database: treat as a failed login, never as a crash
        } finally {
            argon2.wipeArray(password)
        }

    private companion object {
        const val SALT_BYTES = 16
        const val HASH_BYTES = 32
    }
}
