package com.nexo.data.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** The refresh decision trusts the token's server-issued `exp` over the device-derived `expiresAt`. */
class SupabaseSessionExpiryTest {
    private fun jwt(exp: Long): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val header = encoder.encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray())
        val payload = encoder.encodeToString("""{"sub":"user-1","exp":$exp,"role":"authenticated"}""".toByteArray())
        return "$header.$payload.signature"
    }

    @Test
    fun readsExpFromTheTokenPayload() {
        assertEquals(1_800_000_000L, SupabaseSessionManager.jwtExpirySeconds(jwt(1_800_000_000L)))
    }

    @Test
    fun expiredTokenIsRefreshedEvenWhenLocalExpiresAtLooksValid() {
        // Token was received while the device ran 10 min ahead, so the local
        // expiresAt is 10 min later than the real one; the real one has passed.
        val needs =
            SupabaseSessionManager.needsRefresh(
                accessToken = jwt(exp = NOW_S - 457),
                localExpiresAtSeconds = NOW_S + 143,
                deviceNowMillis = NOW_S * 1000,
                clockOffsetMillis = null,
            )

        assertTrue(needs)
    }

    @Test
    fun validTokenIsNotRefreshed() {
        val needs =
            SupabaseSessionManager.needsRefresh(
                accessToken = jwt(exp = NOW_S + 3_000),
                localExpiresAtSeconds = NOW_S + 3_000,
                deviceNowMillis = NOW_S * 1000,
                clockOffsetMillis = 0L,
            )

        assertFalse(needs)
    }

    @Test
    fun clockOffsetMovesNowToTheServersClock() {
        val token = jwt(exp = NOW_S + 300)

        // Device 10 min ahead of the server: server now is NOW - 600, token has 900 s left.
        assertFalse(
            SupabaseSessionManager.needsRefresh(token, 0L, (NOW_S + 600) * 1000, clockOffsetMillis = 600_000L),
        )
        // Device 10 min behind the server: server now is NOW + 600, token expired 300 s ago.
        assertTrue(
            SupabaseSessionManager.needsRefresh(token, Long.MAX_VALUE, NOW_S * 1000, clockOffsetMillis = -600_000L),
        )
    }

    @Test
    fun undecodableTokenFallsBackToLocalExpiresAt() {
        assertNull(SupabaseSessionManager.jwtExpirySeconds("not-a-jwt"))
        assertNull(SupabaseSessionManager.jwtExpirySeconds("a.%%%.c"))

        assertTrue(SupabaseSessionManager.needsRefresh("not-a-jwt", NOW_S + 30, NOW_S * 1000, null))
        assertFalse(SupabaseSessionManager.needsRefresh("not-a-jwt", NOW_S + 3_000, NOW_S * 1000, null))
    }

    private companion object {
        const val NOW_S = 1_800_000_000L
    }
}
