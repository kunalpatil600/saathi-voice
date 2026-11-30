package com.saathi.app.auth

import com.saathi.protocol.LoginRequest
import com.saathi.protocol.LoginResponse
import com.saathi.protocol.ProtocolJson
import com.saathi.protocol.RefreshRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** Result of a login call, already sorted into the cases the UI shows differently. */
sealed interface LoginOutcome {
    data class Success(val response: LoginResponse) : LoginOutcome
    data object InvalidCredentials : LoginOutcome
    data object TooManyAttempts : LoginOutcome
    data object NoInternet : LoginOutcome
    data object ServerProblem : LoginOutcome
}

/** Result of exchanging the refresh token for new tokens. */
sealed interface RefreshOutcome {
    data class Success(val response: LoginResponse) : RefreshOutcome
    /** The refresh token is no longer accepted: the user must log in again. */
    data object Rejected : RefreshOutcome
    data object NoInternet : RefreshOutcome
    /** Server fault or rate limit; the stored session stays, try again later. */
    data object ServerProblem : RefreshOutcome
}

/** The auth endpoints; [AuthApi] over HTTP, a fake in tests. */
interface AuthBackend {
    suspend fun login(email: String, password: String): LoginOutcome
    suspend fun refresh(refreshToken: String): RefreshOutcome
}

/** `POST /v1/auth/login` and `POST /v1/auth/refresh` against the Saathi backend. */
class AuthApi(
    private val client: OkHttpClient,
    private val baseUrl: String,
) : AuthBackend {

    override suspend fun login(email: String, password: String): LoginOutcome {
        val body = ProtocolJson.encodeToString(LoginRequest.serializer(), LoginRequest(email, password))
        return when (val result = post("/v1/auth/login", body)) {
            is HttpResult.Ok -> LoginOutcome.Success(result.response)
            is HttpResult.Status -> when (result.code) {
                401 -> LoginOutcome.InvalidCredentials
                429 -> LoginOutcome.TooManyAttempts
                else -> LoginOutcome.ServerProblem // 400 can't happen after client-side validation; 5xx = server fault
            }
            HttpResult.NoInternet -> LoginOutcome.NoInternet
            HttpResult.BadResponse -> LoginOutcome.ServerProblem
        }
    }

    override suspend fun refresh(refreshToken: String): RefreshOutcome {
        val body = ProtocolJson.encodeToString(RefreshRequest.serializer(), RefreshRequest(refreshToken))
        return when (val result = post("/v1/auth/refresh", body)) {
            is HttpResult.Ok -> RefreshOutcome.Success(result.response)
            is HttpResult.Status -> if (result.code == 401) RefreshOutcome.Rejected else RefreshOutcome.ServerProblem
            HttpResult.NoInternet -> RefreshOutcome.NoInternet
            HttpResult.BadResponse -> RefreshOutcome.ServerProblem
        }
    }

    private sealed interface HttpResult {
        data class Ok(val response: LoginResponse) : HttpResult
        data class Status(val code: Int) : HttpResult
        data object NoInternet : HttpResult
        data object BadResponse : HttpResult
    }

    private suspend fun post(path: String, json: String): HttpResult = runInterruptible(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("${baseUrl.trimEnd('/')}$path")
                .post(json.toRequestBody(JSON))
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code == 200) {
                    HttpResult.Ok(ProtocolJson.decodeFromString(LoginResponse.serializer(), response.body.string()))
                } else {
                    HttpResult.Status(response.code)
                }
            }
        } catch (_: IOException) {
            HttpResult.NoInternet
        } catch (_: SerializationException) {
            HttpResult.BadResponse
        } catch (_: IllegalArgumentException) {
            HttpResult.BadResponse // malformed body or base URL
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
