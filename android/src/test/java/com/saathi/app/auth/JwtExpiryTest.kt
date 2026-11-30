package com.saathi.app.auth

import org.junit.Test
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JwtExpiryTest {

    private fun jwt(payload: String): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return enc.encodeToString("""{"alg":"HS256"}""".toByteArray()) + "." + enc.encodeToString(payload.toByteArray()) + ".sig"
    }

    @Test
    fun readsTheExpiry() {
        assertEquals(1_800_000_000L, JwtExpiry.of(jwt("""{"sub":"u1","typ":"access","exp":1800000000}""")))
    }

    @Test
    fun malformedTokensHaveNone() {
        assertNull(JwtExpiry.of("not-a-jwt"))
        assertNull(JwtExpiry.of(jwt("""{"sub":"u1"}""")))
        assertNull(JwtExpiry.of("a.%%%.c"))
    }
}
