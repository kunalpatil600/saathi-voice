package com.saathi.app.ui.home

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.saathi.app.AppContainer
import com.saathi.app.voice.MayaVoiceService
import com.saathi.app.voice.VoiceController
import com.saathi.app.voice.VoiceUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The home screen's window onto Maya. The voice loop itself lives in [AppContainer.voice] so it can
 * keep going in the background ([MayaVoiceService]); this only starts it and forwards presses.
 */
class HomeViewModel(
    private val voice: VoiceController,
    private val appVisible: MutableStateFlow<Boolean>,
    private val startBackground: () -> Unit,
    private val backgroundRunning: () -> Boolean,
) : ViewModel() {

    val state: StateFlow<VoiceUiState> = voice.state

    /** Screen visible and microphone allowed: listen, and keep listening in the background if Android lets us. */
    fun onVisible() {
        appVisible.value = true
        voice.start()
        startBackground()
    }

    /** Screen hidden: the background service keeps Maya going; without it the microphone is released. */
    fun onHidden() {
        appVisible.value = false
        if (!backgroundRunning()) voice.stop()
    }

    fun onTalk() = voice.talkPressed()
    fun onDismissProblem() = voice.dismissProblem()
    fun onContactsPermission(granted: Boolean) = voice.contactsPermissionResult(granted)
    fun onConfirm(yes: Boolean) = voice.confirmAnswer(yes)
    fun onStopTask() = voice.stopTask()

    companion object {
        fun factory(container: AppContainer, context: Context): ViewModelProvider.Factory = viewModelFactory {
            val app = context.applicationContext
            initializer {
                HomeViewModel(
                    voice = container.voice,
                    appVisible = container.appVisible,
                    startBackground = { MayaVoiceService.start(app) },
                    backgroundRunning = { MayaVoiceService.running },
                )
            }
        }
    }
}
