package com.saathi.protocol

import kotlinx.serialization.Serializable

/**
 * REST auth DTOs shared by the app and the backend.
 *
 * `POST /v1/auth/login`
 *  - 200 [LoginResponse]
 *  - 400 [ApiError] `invalid_request`     (missing/oversized fields, bad JSON)
 *  - 401 [ApiError] `invalid_credentials` (unknown email or wrong password; deliberately the same)
 *  - 429 (empty body, `Retry-After` header) when the per-IP login rate limit is hit
 *  - 5xx on server faults (body not guaranteed)
 *
 * `POST /v1/auth/refresh` with [RefreshRequest]
 *  - 200 [LoginResponse] with a new access token **and** a new refresh token (use both from now on)
 *  - 400 [ApiError] `invalid_request`
 *  - 401 [ApiError] `invalid_refresh_token` (expired, malformed, or the user no longer exists): log in again
 *  - 429 (empty body) when the per-IP refresh rate limit is hit
 */
@Serializable
data class LoginRequest(
    val email: String,
    val password: String,
)

@Serializable
data class RefreshRequest(val refreshToken: String)

@Serializable
data class LoginResponse(
    /** JWT, valid for 1 hour. Send as `Authorization: Bearer <token>`. */
    val accessToken: String,
    /** Expiry of [accessToken], Unix epoch seconds. */
    val accessTokenExpiresAt: Long,
    /** JWT, valid for 90 days. Exchanged at `/v1/auth/refresh` for a new pair of tokens. */
    val refreshToken: String,
    /** Expiry of [refreshToken], Unix epoch seconds. */
    val refreshTokenExpiresAt: Long,
    val user: UserDto,
)

@Serializable
data class UserDto(
    val id: String,
    val email: String,
    val displayName: String? = null,
)

@Serializable
data class ApiError(
    /** Machine-readable code, see [ApiErrorCodes]. The app maps it to a message in the user's language. */
    val error: String,
    /** Plain-English fallback for logs and developers. */
    val message: String,
)

object ApiErrorCodes {
    const val INVALID_REQUEST = "invalid_request"
    const val INVALID_CREDENTIALS = "invalid_credentials"
    const val INVALID_REFRESH_TOKEN = "invalid_refresh_token"
    const val INVALID_ACCESS_TOKEN = "invalid_access_token"
}

/** Input limits shared by client-side validation and the server. */
object AuthLimits {
    const val MAX_EMAIL_LENGTH = 254
    const val MAX_PASSWORD_LENGTH = 128
    /** Generous upper bound for a JWT; anything longer is rejected before parsing. */
    const val MAX_TOKEN_LENGTH = 4096
}
