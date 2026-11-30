package com.saathi.app.voice

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.saathi.app.MainActivity
import com.saathi.app.SaathiApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Keeps Maya listening, and her connection to the backend open, while other apps are in front:
 * a recipe opens WhatsApp and then still needs to read the screen, ask "भेजूँ?" and hear the "हाँ".
 *
 * A microphone foreground service with a visible notification ("माया सुन रही है", with Stop). It can
 * only start while Saathi is on screen (Android's rule for background microphone use). It stops by
 * itself after [IDLE_MS] with Saathi in the background and nothing going on, so the mic is never on
 * for long without the user knowing; opening Saathi starts it again.
 */
class MayaVoiceService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private val container get() = (application as SaathiApp).container

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            container.voice.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!goForeground()) {
            // Without the foreground service Maya still works while Saathi is open (HomeViewModel starts her).
            stopSelf()
            return START_NOT_STICKY
        }
        container.voice.start()
        if (watcher == null) watcher = scope.launch { stopWhenIdle() }
        return START_NOT_STICKY
    }

    private suspend fun stopWhenIdle() {
        combine(container.appVisible, container.voice.state) { visible, state ->
            visible || state.task != null || state.confirm != null ||
                state.phase == VoicePhase.LISTENING || state.phase == VoicePhase.THINKING
        }.distinctUntilChanged().collectLatest { busy ->
            if (!busy) {
                delay(IDLE_MS)
                Log.i(TAG, "idle in the background: microphone off")
                container.voice.stop()
                stopSelf()
            }
        }
    }

    private fun goForeground(): Boolean = try {
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        running = true
        true
    } catch (e: Exception) {
        // E.g. started while Saathi was not in front, or the microphone permission is missing.
        Log.w(TAG, "can't run in the background", e)
        false
    }

    private fun notification() = NotificationCompat.Builder(this, channel())
        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
        .setContentTitle("माया सुन रही है · Maya is listening")
        .setContentText("\"हे माया\" बोलिए · Say \"Hey Maya\"")
        .setOngoing(true)
        .setSilent(true)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .addAction(
            0, "रोकें · Stop",
            PendingIntent.getService(
                this, 1, Intent(this, MayaVoiceService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    private fun channel(): String {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "माया · Maya", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shows while Maya can hear \"Hey Maya\""
                },
            )
        }
        return CHANNEL
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        if (!container.appVisible.value) container.voice.stop()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MayaVoiceService"
        private const val CHANNEL = "maya_voice"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_STOP = "com.saathi.app.STOP_MAYA"
        private const val IDLE_MS = 5 * 60_000L

        /** True while the foreground service holds the microphone for the background. */
        @Volatile
        var running = false
            private set

        /** Call while Saathi is on screen. */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, MayaVoiceService::class.java)) }
                .onFailure { Log.w(TAG, "service not started", it) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MayaVoiceService::class.java))
        }
    }
}
