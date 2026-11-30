package com.saathi.backend.auth

import com.saathi.protocol.ApiError
import com.saathi.protocol.ApiErrorCodes
import com.saathi.protocol.AuthLimits
import com.saathi.protocol.LoginRequest
import com.saathi.protocol.LoginResponse
import com.saathi.protocol.RefreshRequest
import com.saathi.protocol.UserDto
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory

val LOGIN_RATE_LIMIT = RateLimitName("login")
val REFRESH_RATE_LIMIT = RateLimitName("refresh")

private val log = LoggerFactory.getLogger("auth")

/** `POST /v1/auth/login` and `POST /v1/auth/refresh`. Response shapes are documented on [LoginRequest] in the protocol module. */
fun Route.authRoutes(auth: AuthService) {
    rateLimit(LOGIN_RATE_LIMIT) {
        post("/v1/auth/login") {
            val request = try {
                call.receive<LoginRequest>()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@post call.badRequest("Body must be JSON: {\"email\": ..., \"password\": ...}")
            }

            val email = request.email.trim()
            if (email.isEmpty() || email.length > AuthLimits.MAX_EMAIL_LENGTH ||
                request.password.isEmpty() || request.password.length > AuthLimits.MAX_PASSWORD_LENGTH
            ) {
                return@post call.badRequest("Email and password are required and must not be too long.")
            }

            when (val result = auth.login(email, request.password)) {
                is LoginResult.Success -> {
                    log.info("login ok user={}", result.user.id)
                    call.respond(HttpStatusCode.OK, tokenResponse(result.user, result.tokens))
                }
                LoginResult.InvalidCredentials -> {
                    // Never log the email or password; the IP is enough to spot brute force.
                    log.info("login failed from {}", call.request.local.remoteAddress)
                    call.respond(
                        HttpStatusCode.Unauthorized,
                        ApiError(ApiErrorCodes.INVALID_CREDENTIALS, "Email or password is incorrect."),
                    )
                }
            }
        }
    }

    rateLimit(REFRESH_RATE_LIMIT) {
        post("/v1/auth/refresh") {
            val request = try {
                call.receive<RefreshRequest>()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@post call.badRequest("Body must be JSON: {\"refreshToken\": ...}")
            }
            if (request.refreshToken.isBlank() || request.refreshToken.length > AuthLimits.MAX_TOKEN_LENGTH) {
                return@post call.badRequest("refreshToken is required.")
            }
            when (val result = auth.refresh(request.refreshToken)) {
                is RefreshResult.Success -> {
                    log.info("refresh ok user={}", result.user.id)
                    call.respond(HttpStatusCode.OK, tokenResponse(result.user, result.tokens))
                }
                RefreshResult.Invalid -> {
                    log.info("refresh rejected from {}", call.request.local.remoteAddress)
                    call.respond(
                        HttpStatusCode.Unauthorized,
                        ApiError(ApiErrorCodes.INVALID_REFRESH_TOKEN, "Refresh token is invalid or expired. Log in again."),
                    )
                }
            }
        }
    }
}

private fun tokenResponse(user: UserRecord, tokens: IssuedTokens) = LoginResponse(
    accessToken = tokens.accessToken,
    accessTokenExpiresAt = tokens.accessExpiresAt.epochSecond,
    refreshToken = tokens.refreshToken,
    refreshTokenExpiresAt = tokens.refreshExpiresAt.epochSecond,
    user = UserDto(id = user.id.toString(), email = user.email, displayName = user.displayName),
)

private suspend fun ApplicationCall.badRequest(message: String) =
    respond(HttpStatusCode.BadRequest, ApiError(ApiErrorCodes.INVALID_REQUEST, message))
