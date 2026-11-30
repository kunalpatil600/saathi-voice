package com.saathi.app.auth

import com.saathi.protocol.LoginResponse
import kotlinx.serialization.Serializable

/** What the app keeps after a successful login. Stored encrypted by [TokenStore]. */
@Serializable
data class AuthSession(
    val accessToken: String,
    /** Unix epoch seconds. */
    val accessTokenExpiresAt: Long,
    val refreshToken: String,
    /** Unix epoch seconds. */
    val refreshTokenExpiresAt: Long,
    val userId: String,
    val email: String,
    val displayName: String?,
) {
    fun isRefreshExpired(nowEpochSeconds: Long): Boolean = nowEpochSeconds >= refreshTokenExpiresAt

    companion object {
        fun from(response: LoginResponse) = AuthSession(
            accessToken = response.accessToken,
            accessTokenExpiresAt = response.accessTokenExpiresAt,
            refreshToken = response.refreshToken,
            refreshTokenExpiresAt = response.refreshTokenExpiresAt,
            userId = response.user.id,
            email = response.user.email,
            displayName = response.user.displayName,
        )
    }
}
