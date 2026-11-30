package com.saathi.app.device

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.PressKey
import com.saathi.protocol.ReadScreen
import com.saathi.protocol.ScrollDirection
import com.saathi.protocol.ScrollScreen
import com.saathi.protocol.SystemKey
import com.saathi.protocol.TapElement
import com.saathi.protocol.TypeText
import com.saathi.protocol.render
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * **Debug builds only.** Lets a developer drive the screen layer from a computer, to check it on a real phone
 * before the backend agent exists. Only callers holding `android.permission.DUMP` (the adb shell) can send it.
 *
 * ```
 * adb shell am broadcast -a com.saathi.app.DEBUG_SCREEN --es cmd read
 * adb shell am broadcast -a com.saathi.app.DEBUG_SCREEN --es cmd tap --ei index 5
 * adb shell am broadcast -a com.saathi.app.DEBUG_SCREEN --es cmd type --ei index 2 --es text "namaste"
 * adb shell am broadcast -a com.saathi.app.DEBUG_SCREEN --es cmd scroll --es dir down
 * adb shell am broadcast -a com.saathi.app.DEBUG_SCREEN --es cmd back
 * adb shell am broadcast -a com.saathi.app.DEBUG_SCREEN --es cmd page          # read_page: the whole page's text
 * adb shell am broadcast -a com.saathi.app.DEBUG_SCREEN --es cmd confirm   # the user's "yes" to the last tap that asked
 * adb logcat -s SaathiScreen
 * ```
 * The safety rules apply exactly as for the backend (money apps, secret fields, confirmation).
 */
class DebugScreenReceiver(private val controller: ScreenController) : BroadcastReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var lastObservation: String? = null
    private var lastPackage: String? = null
    /** The last tap that asked for confirmation: "confirm" grants exactly that one. */
    private var lastAsk: ScreenOutcome? = null

    override fun onReceive(context: Context, intent: Intent) {
        val cmd = intent.getStringExtra("cmd") ?: "read"
        val index = intent.getIntExtra("index", -1)
        scope.launch {
            if (cmd == "confirm") {
                val ask = lastAsk
                if (ask == null) Log.i(TAG, "confirm: no tap asked for confirmation") else {
                    controller.confirmGate.allowOnce(lastPackage, ask.confirmLabel.orEmpty(), ask.target)
                    Log.i(TAG, "confirm: next tap on \"${ask.confirmLabel}\" allowed once")
                }
                return@launch
            }
            val id = lastObservation.orEmpty()
            val action: DeviceAction = when (cmd) {
                "tap" -> TapElement(id, index)
                "long" -> TapElement(id, index, long = true)
                "type" -> TypeText(id, index, intent.getStringExtra("text").orEmpty())
                "scroll" -> ScrollScreen(ScrollDirection.valueOf((intent.getStringExtra("dir") ?: "down").uppercase()))
                "back" -> PressKey(SystemKey.BACK)
                "home" -> PressKey(SystemKey.HOME)
                "page" -> com.saathi.protocol.ReadPage()
                else -> ReadScreen
            }
            val outcome = controller.run(action)
            outcome.screen?.let { s ->
                lastObservation = s.observationId
                lastPackage = s.packageName
            }
            lastAsk = outcome.takeIf { it.error == com.saathi.protocol.ActionErrorCodes.NEEDS_CONFIRMATION }
            Log.i(TAG, "$cmd -> ${outcome.error ?: "ok"}")
            outcome.text?.lines()?.forEach { Log.i(TAG, "page| $it") }
            outcome.screen?.render()?.lines()?.forEach { Log.i(TAG, it) }
        }
    }

    companion object {
        private const val TAG = "SaathiScreen"
        const val ACTION = "com.saathi.app.DEBUG_SCREEN"

        fun register(context: Context, controller: ScreenController): DebugScreenReceiver {
            val receiver = DebugScreenReceiver(controller)
            context.registerReceiver(receiver, IntentFilter(ACTION), "android.permission.DUMP", null, Context.RECEIVER_EXPORTED)
            return receiver
        }
    }
}
