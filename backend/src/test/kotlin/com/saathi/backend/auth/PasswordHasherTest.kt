package com.saathi.backend.auth

import com.saathi.backend.testHasher
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PasswordHasherTest {

    @Test
    fun hashIsArgon2idPhcString() {
        val hash = Argon2idPasswordHasher().hash("correct horse".toCharArray())
        assertTrue(hash.startsWith("\$argon2id\$v=19\$m=65536,t=3,p=1\$"), hash)
    }

    @Test
    fun verifiesCorrectPasswordOnly() {
        val hash = testHasher.hash("correct horse".toCharArray())
        assertTrue(testHasher.verify(hash, "correct horse".toCharArray()))
        assertFalse(testHasher.verify(hash, "Correct horse".toCharArray()))
        assertFalse(testHasher.verify(hash, "".toCharArray()))
    }

    @Test
    fun saltMakesEveryHashDifferent() {
        assertNotEquals(testHasher.hash("same".toCharArray()), testHasher.hash("same".toCharArray()))
    }

    @Test
    fun malformedHashIsAFailedLoginNotACrash() {
        assertFalse(testHasher.verify("not-a-hash", "anything".toCharArray()))
        assertFalse(testHasher.verify("", "anything".toCharArray()))
    }

    @Test
    fun hashUnicodePasswords() {
        val hash = testHasher.hash("पासवर्ड123".toCharArray())
        assertTrue(testHasher.verify(hash, "पासवर्ड123".toCharArray()))
    }
}
