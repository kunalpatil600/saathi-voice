package com.saathi.app

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import com.saathi.app.actions.AndroidActionRunner
import com.saathi.app.auth.AuthApi
import com.saathi.app.auth.AuthRepository
import com.saathi.app.auth.TokenStore
import com.saathi.app.device.ScreenController
import com.saathi.app.voice.AndroidMicrophone
import com.saathi.app.voice.AudioTrackSpeaker
import com.saathi.app.voice.Speaker
import com.saathi.app.voice.MayaSocket
import com.saathi.app.voice.MayaVoiceService
import com.saathi.app.voice.SherpaWakeWordDetector
import com.saathi.app.voice.ToneCues
import com.saathi.app.voice.VoiceController
import com.saathi.protocol.Hello
import com.saathi.protocol.PROTOCOL_VERSION
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.UUID
import java.util.concurrent.TimeUnit

class SaathiApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

/** Manual dependency wiring; small enough that a DI framework isn't worth it yet. */
class AppContainer(private val app: Application) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    val authRepository = AuthRepository(
        api = AuthApi(http, BuildConfig.API_BASE_URL),
        store = TokenStore(app),
    )

    /** Reads and operates other apps' screens through the accessibility service (when it is on). */
    val screenController = ScreenController(app)

    /** Random per-install id sent in `hello`; not tied to the user or the hardware. */
    private val deviceId: String by lazy {
        val prefs = app.getSharedPreferences("saathi_device", Context.MODE_PRIVATE)
        prefs.getString("id", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("id", it).apply() }
    }

    /** True while a Saathi screen is in front (Maya's background service uses it to decide when to stop). */
    val appVisible = MutableStateFlow(false)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val voiceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    /**
     * Maya's one voice loop for the whole app. Owned here, not by a screen, so it keeps running in
     * the background while [MayaVoiceService] is on; screens only show it and send presses to it.
     */
    val voice: VoiceController by lazy { voiceController(voiceScope) }

    /** Signs out: microphone off, background service stopped, Maya's screen cleared. */
    fun signOut() {
        voice.forget()
        MayaVoiceService.stop(app)
        authRepository.logout()
    }

    /** [scope] must run one event at a time. */
    private fun voiceController(scope: CoroutineScope) = VoiceController(
        scope = scope,
        mic = AndroidMicrophone(),
        loadWakeWord = {
            withContext(Dispatchers.IO) {
                runCatching { SherpaWakeWordDetector(app.assets) }
                    .onFailure { Log.e("Saathi", "Wake word unavailable; talk button still works", it) }
                    .getOrNull()
            }
        },
        link = MayaSocket(
            http = http,
            baseUrl = BuildConfig.API_BASE_URL,
            tokens = authRepository,
            scope = scope,
            hello = {
                Hello(
                    protocolVersion = PROTOCOL_VERSION,
                    deviceId = deviceId,
                    appVersion = BuildConfig.VERSION_NAME,
                    androidSdk = Build.VERSION.SDK_INT,
                    language = null, // auto-detect until onboarding asks for a language
                )
            },
        ),
        cues = ToneCues(),
        speaker = runCatching { AudioTrackSpeaker(app) as Speaker }
            .onFailure { Log.e("Saathi", "Maya's voice unavailable; her lines are still shown", it) }
            .getOrDefault(Speaker.Silent),
        actions = AndroidActionRunner(app, screenController),
        allowTap = screenController.confirmGate::allowOnce,
        revokeTap = screenController.confirmGate::clear,
        log = { Log.i("SaathiVoice", it) },
    )
}
