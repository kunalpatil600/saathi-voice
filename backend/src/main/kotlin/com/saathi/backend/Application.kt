package com.saathi.backend

import com.saathi.backend.auth.Argon2idPasswordHasher
import com.saathi.backend.auth.AuthService
import com.saathi.backend.auth.JdbcUserRepository
import com.saathi.backend.auth.LOGIN_RATE_LIMIT
import com.saathi.backend.auth.REFRESH_RATE_LIMIT
import com.saathi.backend.auth.TokenService
import com.saathi.backend.auth.authRoutes
import com.saathi.backend.cli.CreateUserCommand
import com.saathi.backend.db.Database
import com.saathi.backend.brain.MayaBrain
import com.saathi.backend.agent.AppNotes
import com.saathi.backend.agent.ClaudeAgentModel
import com.saathi.backend.agent.ScreenAgent
import com.saathi.backend.brain.RuleBasedBrain
import com.saathi.backend.memory.ShortMemory
import com.saathi.backend.session.SessionLimits
import com.saathi.backend.session.sessionRoutes
import com.saathi.backend.speech.SarvamSttProvider
import com.saathi.backend.speech.SttProvider
import com.saathi.backend.speech.UnconfiguredSttProvider
import com.saathi.backend.speech.CachingTranslator
import com.saathi.backend.speech.CachingTtsProvider
import com.saathi.backend.speech.SarvamTranslator
import com.saathi.backend.speech.SarvamTtsProvider
import com.saathi.backend.speech.Translator
import com.saathi.backend.speech.TtsProvider
import com.saathi.backend.web.TRY_RATE_LIMIT
import com.saathi.backend.web.webRoutes
import com.saathi.protocol.ApiError
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.response.respond
import io.ktor.http.ContentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val USAGE = """Usage:
  backend                                   start the server (configuration from environment, see .env.example)
  backend create-user --email E [--name N]  create a login; the password is read from stdin"""

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        null -> startServer()
        "create-user" -> exitProcess(CreateUserCommand.run(args.drop(1)))
        else -> {
            System.err.println(USAGE)
            exitProcess(2)
        }
    }
}

private fun startServer() {
    val config = BackendConfig.fromEnv()
    val dataSource = Database.connect(config.database)
    val authService = AuthService(
        users = JdbcUserRepository(dataSource),
        hasher = Argon2idPasswordHasher(),
        tokens = TokenService(config.jwt),
    )
    val sarvamHttp = config.sarvam?.let {
        HttpClient(OkHttp) {
            install(HttpTimeout) {
                connectTimeoutMillis = 5_000
                requestTimeoutMillis = 20_000
            }
        }
    }
    val stt: SttProvider = config.sarvam?.let { sarvam -> SarvamSttProvider(sarvamHttp!!, sarvam) }
        ?: UnconfiguredSttProvider.also {
            LoggerFactory.getLogger("startup").warn("SARVAM_API_KEY is not set: speech-to-text will answer stt_unavailable")
        }
    val tts: TtsProvider? = config.sarvam?.takeIf { it.voice }?.let { sarvam ->
        LoggerFactory.getLogger("startup").info("Maya's voice: {} ({})", sarvam.ttsModel, sarvam.ttsSpeaker)
        CachingTtsProvider(SarvamTtsProvider(sarvamHttp!!, sarvam))
    }
    val translator: Translator? = config.sarvam?.let { sarvam -> CachingTranslator(SarvamTranslator(sarvamHttp!!, sarvam)) }
    val agent = config.claude?.let { claude ->
        LoggerFactory.getLogger("startup").info("screen agent: {} (effort {})", claude.model, claude.effort)
        ScreenAgent(
            ClaudeAgentModel(claude), AppNotes.load(AppNotes.defaultDir()),
            maxSteps = claude.maxStepsPerTask,
            maxTaskPromptTokens = claude.maxTaskPromptTokens,
            maxThreadPromptTokens = claude.maxThreadPromptTokens,
        )
    } ?: null.also {
        LoggerFactory.getLogger("startup").warn("ANTHROPIC_API_KEY is not set: no screen agent, only rules and recipes")
    }
    val missingKeys = listOfNotNull(
        "SARVAM_API_KEY (voice)".takeIf { config.sarvam == null },
        "ANTHROPIC_API_KEY (AI agent)".takeIf { config.claude == null },
    )
    if (missingKeys.isNotEmpty()) {
        LoggerFactory.getLogger("startup").warn(
            "\n*** Key not set: {}. The server starts and the web page works; those features stay off.\n" +
                "*** To turn them on: cp .env.example .env, fill in the keys, and start again (docker compose up --build).",
            missingKeys.joinToString(", "),
        )
    }
    embeddedServer(Netty, port = config.port, host = "0.0.0.0") {
        module(authService, stt, RuleBasedBrain(agentAvailable = agent != null), agent, config.limits, tts, translator)
    }.start(wait = true)
}

/** Login attempts allowed per client IP per minute. */
const val LOGIN_ATTEMPTS_PER_MINUTE = 10

/** Token refreshes allowed per client IP per minute (a phone needs about one per hour). */
const val REFRESH_ATTEMPTS_PER_MINUTE = 30

/** "Try Maya" requests from the web page allowed per client IP per minute. */
const val TRY_ATTEMPTS_PER_MINUTE = 30

/** Name of the JWT authentication provider that checks access tokens. */
const val ACCESS_AUTH = "access"

fun Application.module(
    authService: AuthService,
    stt: SttProvider,
    brain: MayaBrain,
    agent: ScreenAgent? = null,
    limits: SessionLimits = SessionLimits(),
    tts: TtsProvider? = null,
    translator: Translator? = null,
) {
    install(CallLogging)
    install(ContentNegotiation) {
        json(Json { ignoreUnknownKeys = true; encodeDefaults = true })
    }
    install(RateLimit) {
        register(LOGIN_RATE_LIMIT) {
            rateLimiter(limit = LOGIN_ATTEMPTS_PER_MINUTE, refillPeriod = 1.minutes)
            // Behind a reverse proxy, install ForwardedHeaders so this is the real client IP.
            requestKey { call -> call.request.local.remoteAddress }
        }
        register(REFRESH_RATE_LIMIT) {
            rateLimiter(limit = REFRESH_ATTEMPTS_PER_MINUTE, refillPeriod = 1.minutes)
            requestKey { call -> call.request.local.remoteAddress }
        }
        register(TRY_RATE_LIMIT) {
            rateLimiter(limit = TRY_ATTEMPTS_PER_MINUTE, refillPeriod = 1.minutes)
            requestKey { call -> call.request.local.remoteAddress }
        }
    }
    install(Authentication) {
        jwt(ACCESS_AUTH) {
            verifier(authService.tokens.accessVerifier())
            validate { credential -> credential.payload.subject?.let { JWTPrincipal(credential.payload) } }
            challenge { _, _ ->
                call.respond(HttpStatusCode.Unauthorized, ApiError(com.saathi.protocol.ApiErrorCodes.INVALID_ACCESS_TOKEN, "Access token missing, invalid or expired."))
            }
        }
    }
    install(WebSockets) {
        pingPeriod = 15.seconds
        timeout = 30.seconds
        maxFrameSize = 1L shl 20 // 1 MiB: enough for an audio chunk, small enough to bound memory
        masking = false
    }
    routing {
        get("/health") { call.respondText("ok", ContentType.Text.Plain) }
        webRoutes(stt, brain, agent, tts)
        authRoutes(authService)
        authenticate(ACCESS_AUTH) {
            sessionRoutes(stt, brain, agent, ShortMemory(), limits, authService.tokens.accessVerifier(), tts, translator)
        }
    }
}
