package com.saathi.app.device

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Maya's eyes and hands on other apps: reads the screen through the accessibility tree and performs
 * taps, typing, scrolling and back/home. All decisions are made elsewhere ([ScreenController] with the
 * safety rules); this service only holds the system connection.
 *
 * The user turns it on once in Settings → Accessibility → Saathi. On a sideloaded APK, Android 13+
 * first requires "Allow restricted settings" in Saathi's App info menu.
 */
class MayaAccessibilityService : AccessibilityService() {

    private var debugReceiver: DebugScreenReceiver? = null
    private var overlay: MayaOverlay? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val container = (application as com.saathi.app.SaathiApp).container
        overlay = MayaOverlay(this, container.voice, container.appVisible).also { it.start() }
        if (com.saathi.app.BuildConfig.DEBUG) {
            val controller = (application as com.saathi.app.SaathiApp).container.screenController
            debugReceiver = DebugScreenReceiver.register(this, controller)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen changes are detected by re-reading the tree after an action (see ScreenController.settle).
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        overlay?.close()
        overlay = null
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        debugReceiver?.let { runCatching { unregisterReceiver(it) } }
        overlay?.close()
        overlay = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    companion object {
        /** The connected service, or null when screen access is off. */
        @Volatile
        var instance: MayaAccessibilityService? = null
            private set

        /** Whether the user has turned the service on in Settings (it may still be connecting). */
        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val me = ComponentName(context, MayaAccessibilityService::class.java)
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
