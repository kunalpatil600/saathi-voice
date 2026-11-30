package com.saathi.backend

/**
 * Runtime configuration, read from environment variables (see `.env.example`).
 * Secrets and provider keys live only on the server; the app never sees them.
 */
data class BackendConfig(
    val port: Int,
    val database: DatabaseConfig,
    val jwt: JwtConfig,
    /** Null when `SARVAM_API_KEY` is unset: the server starts, voice turns answer `stt_unavailable`. */
    val sarvam: com.saathi.backend.speech.SarvamConfig?,
    /** Null when `ANTHROPIC_API_KEY` is unset: no screen agent, requests the rules don't know get the polite fallback. */
    val claude: com.saathi.backend.agent.ClaudeConfig?,
    /** Per-user rates for the paid calls (speech-to-text, Claude tasks). */
    val limits: com.saathi.backend.session.SessionLimits = com.saathi.backend.session.SessionLimits(),
) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()): BackendConfig = BackendConfig(
            port = env["PORT"]?.toIntOrNull() ?: 8080,
            database = DatabaseConfig.fromEnv(env),
            jwt = JwtConfig(
                accessSecret = env.secretOrRandom("JWT_ACCESS_SECRET"),
                refreshSecret = env.secretOrRandom("JWT_REFRESH_SECRET"),
            ),
            sarvam = env["SARVAM_API_KEY"]?.takeIf { it.isNotBlank() }?.let { key ->
                val defaults = com.saathi.backend.speech.SarvamConfig(apiKey = key)
                defaults.copy(
                    baseUrl = env["SARVAM_BASE_URL"]?.takeIf { it.isNotBlank() } ?: defaults.baseUrl,
                    sttModel = env["SARVAM_STT_MODEL"]?.takeIf { it.isNotBlank() } ?: defaults.sttModel,
                    voice = env["MAYA_VOICE"]?.trim()?.lowercase() != "off",
                    ttsModel = env["SARVAM_TTS_MODEL"]?.takeIf { it.isNotBlank() } ?: defaults.ttsModel,
                    ttsSpeaker = env["SARVAM_TTS_SPEAKER"]?.takeIf { it.isNotBlank() } ?: defaults.ttsSpeaker,
                    ttsPace = env["SARVAM_TTS_PACE"]?.toDoubleOrNull()?.coerceIn(0.5, 2.0) ?: defaults.ttsPace,
                    ttsTemperature = env["SARVAM_TTS_TEMPERATURE"]?.toDoubleOrNull()?.coerceIn(0.01, 1.0) ?: defaults.ttsTemperature,
                )
            },
            claude = env["ANTHROPIC_API_KEY"]?.takeIf { it.isNotBlank() }?.let { key ->
                val defaults = com.saathi.backend.agent.ClaudeConfig(apiKey = key)
                defaults.copy(
                    model = env["AGENT_MODEL"]?.takeIf { it.isNotBlank() } ?: defaults.model,
                    effort = env["AGENT_EFFORT"]?.takeIf { it.isNotBlank() } ?: defaults.effort,
                    maxStepsPerTask = env["AGENT_MAX_STEPS"]?.toIntOrNull() ?: defaults.maxStepsPerTask,
                    maxTaskPromptTokens = env["TASK_MAX_PROMPT_TOKENS"]?.toLongOrNull() ?: defaults.maxTaskPromptTokens,
                    maxThreadPromptTokens = env["THREAD_MAX_PROMPT_TOKENS"]?.toLongOrNull() ?: defaults.maxThreadPromptTokens,
                )
            },
            limits = com.saathi.backend.session.SessionLimits().let { defaults ->
                com.saathi.backend.session.SessionLimits(
                    utterancesPerMinute = env["USER_UTTERANCES_PER_MINUTE"]?.toIntOrNull() ?: defaults.utterancesPerMinute,
                    agentTasksPer10Minutes = env["USER_AGENT_TASKS_PER_10_MIN"]?.toIntOrNull() ?: defaults.agentTasksPer10Minutes,
                )
            },
        )

        /**
         * The secret from [name]; when it is not set, a random one for this run only (so the server starts with no
         * .env at all; logins then last until the next restart). A secret that is set but too short is an error.
         */
        private fun Map<String, String>.secretOrRandom(name: String): String {
            val value = this[name]?.takeIf { it.isNotBlank() } ?: run {
                org.slf4j.LoggerFactory.getLogger("startup")
                    .warn("{} is not set: using a random secret for this run (phones must log in again after a restart)", name)
                val bytes = ByteArray(48).also { java.security.SecureRandom().nextBytes(it) }
                return java.util.Base64.getEncoder().encodeToString(bytes)
            }
            check(value.toByteArray().size >= JwtConfig.MIN_SECRET_BYTES) {
                "$name must be at least ${JwtConfig.MIN_SECRET_BYTES} bytes (generate with: openssl rand -base64 48)"
            }
            return value
        }
    }
}

/** JDBC settings, e.g. url = `jdbc:postgresql://localhost:5432/saathi`. */
data class DatabaseConfig(val url: String, val user: String, val password: String) {
    companion object {
        fun fromEnv(env: Map<String, String> = System.getenv()): DatabaseConfig = DatabaseConfig(
            url = env.require("DATABASE_URL"),
            user = env.require("DATABASE_USER"),
            password = env["DATABASE_PASSWORD"].orEmpty(),
        )
    }
}

private fun Map<String, String>.require(name: String): String =
    this[name]?.takeIf { it.isNotBlank() } ?: error("Missing environment variable $name")

/**
 * JWT settings. Access and refresh tokens are signed with **different** secrets, so a refresh token
 * can never be accepted where an access token is expected (and vice versa).
 */
data class JwtConfig(
    val accessSecret: String,
    val refreshSecret: String,
    val issuer: String = "saathi-backend",
    val audience: String = "saathi-app",
    val accessTtlSeconds: Long = 60 * 60,               // 1 hour
    val refreshTtlSeconds: Long = 90L * 24 * 60 * 60,  // 90 days
) {
    companion object {
        const val MIN_SECRET_BYTES = 32
    }
}
