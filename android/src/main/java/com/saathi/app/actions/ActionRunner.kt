package com.saathi.app.actions

import com.saathi.app.screen.Bounds

import android.Manifest
import android.media.AudioManager
import android.view.KeyEvent
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.saathi.app.device.ScreenController
import com.saathi.protocol.ActionErrorCodes
import com.saathi.protocol.CallContact
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.KnownApps
import com.saathi.protocol.Navigate
import com.saathi.protocol.OpenApp
import com.saathi.protocol.OpenUrl
import com.saathi.protocol.PressKey
import com.saathi.protocol.MediaCommand
import com.saathi.protocol.MediaControl
import com.saathi.protocol.PointAt
import com.saathi.protocol.ReadPage
import com.saathi.protocol.ReadScreen
import com.saathi.protocol.ScreenState
import com.saathi.protocol.ScrollScreen
import com.saathi.protocol.TapElement
import com.saathi.protocol.TypeText
import com.saathi.protocol.WebLinks
import com.saathi.protocol.WhatsAppMessage
import com.saathi.protocol.YouTubeSearch

/** Result of running a [DeviceAction] on the phone. [code] is one of [ActionErrorCodes] when it failed. */
sealed interface ActionOutcome {
    data object Done : ActionOutcome
    /** A screen action finished; [screen] is the screen afterwards ([text]: the page's text, for [ReadPage]). */
    data class Screen(val screen: ScreenState, val text: String? = null) : ActionOutcome
    data class Failed(val code: String, val screen: ScreenState? = null) : ActionOutcome
    /** Needs the contacts permission first; run the action again once it is granted. */
    data object NeedsContacts : ActionOutcome
    /**
     * A send/call/delete… button: ask the user. On a yes, grant [label] in [screen]'s app with
     * [ConfirmGate.allowOnce] and run [retry] (the same tap on this observation).
     */
    data class NeedsConfirmation(
        val label: String,
        val screen: ScreenState,
        val retry: DeviceAction,
        val target: Bounds? = null,
        /** Pay, delete, install, permissions…: only the hold button confirms, never a spoken yes. */
        val holdOnly: Boolean = false,
    ) : ActionOutcome
    /** [PointAt]: the element is at [target]; the phone shows an arrow there with [text]. */
    data class Pointed(val screen: ScreenState, val target: Bounds, val text: String) : ActionOutcome
}

fun interface ActionRunner {
    suspend fun run(action: DeviceAction): ActionOutcome
}

/**
 * Carries out Maya's actions on the phone: app intents (open, call, WhatsApp, YouTube, maps, web pages,
 * media keys) here, screen actions through [ScreenController]. Calls and WhatsApp messages only open the
 * screen with everything filled in; sending or calling needs the user's yes.
 */
class AndroidActionRunner(
    private val context: Context,
    private val screen: ScreenController,
) : ActionRunner {

    private val pm: PackageManager = context.packageManager

    override suspend fun run(action: DeviceAction): ActionOutcome = try {
        when (action) {
            ReadScreen, is ReadPage, is TapElement, is TypeText, is ScrollScreen, is PressKey, is PointAt -> {
                val outcome = screen.run(action)
                when {
                    action is PointAt && outcome.error == null && outcome.screen != null && outcome.target != null ->
                        ActionOutcome.Pointed(outcome.screen, outcome.target, action.text)
                    outcome.error == ActionErrorCodes.NEEDS_CONFIRMATION && action is TapElement && outcome.screen != null ->
                        ActionOutcome.NeedsConfirmation(
                            label = outcome.confirmLabel.orEmpty(),
                            screen = outcome.screen,
                            retry = action.copy(observationId = outcome.screen.observationId),
                            target = outcome.target,
                            holdOnly = outcome.holdOnly,
                        )
                    outcome.error != null -> ActionOutcome.Failed(outcome.error, outcome.screen)
                    outcome.screen != null -> ActionOutcome.Screen(outcome.screen, outcome.text)
                    else -> ActionOutcome.Done
                }
            }
            is OpenApp -> openApp(action)
            // Only plain web addresses: never intent:, file:, javascript: or payment links.
            is OpenUrl -> WebLinks.normalize(action.url)
                ?.let { start(Intent(Intent.ACTION_VIEW, Uri.parse(it)).addCategory(Intent.CATEGORY_BROWSABLE)) }
                ?: ActionOutcome.Failed(ActionErrorCodes.FAILED)
            is CallContact -> withNumber(action.contactName) { number ->
                start(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)))
            }
            is Navigate -> navigate(action.destination)
            is YouTubeSearch -> youTube(action.query)
            is MediaControl -> media(action.control)
            is WhatsAppMessage -> withNumber(action.contactName) { number -> whatsApp(number, action.text) }
        }
    } catch (e: ActivityNotFoundException) {
        Log.w(TAG, "no app for $action", e)
        ActionOutcome.Failed(ActionErrorCodes.APP_NOT_FOUND)
    } catch (e: SecurityException) {
        Log.w(TAG, "not allowed: $action", e)
        ActionOutcome.Failed(ActionErrorCodes.FAILED)
    }

    private fun openApp(action: OpenApp): ActionOutcome {
        val known = action.appKey?.let(KnownApps::byKey)
        // 1. The usual package for a known app.
        known?.packages?.firstNotNullOfOrNull { pm.getLaunchIntentForPackage(it) }?.let { return start(it) }
        action.packageName?.let { pm.getLaunchIntentForPackage(it) }?.let { return start(it) }
        // 2. System apps differ per brand: ask Android for "the camera", "the dialer", ...
        known?.let { genericIntent(it.key) }?.let { intent ->
            if (intent.resolveActivity(pm) != null) return start(intent)
        }
        // 3. Match the spoken name against installed apps' labels ("फ्लिपकार्ट" → "Flipkart").
        val launchable = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val names = listOfNotNull(action.appName) + known?.aliases.orEmpty()
        val match = names.firstNotNullOfOrNull { spoken ->
            NameMatcher.best(spoken, launchable) { it.loadLabel(pm).toString() }
        } ?: return ActionOutcome.Failed(ActionErrorCodes.APP_NOT_FOUND)
        return start(pm.getLaunchIntentForPackage(match.activityInfo.packageName) ?: return ActionOutcome.Failed(ActionErrorCodes.APP_NOT_FOUND))
    }

    private fun genericIntent(key: String): Intent? = when (key) {
        "phone" -> Intent(Intent.ACTION_DIAL)
        "camera" -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        "settings" -> Intent(Settings.ACTION_SETTINGS)
        "clock" -> Intent(AlarmClock.ACTION_SHOW_ALARMS)
        "gallery" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY)
        "calculator" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALCULATOR)
        "calendar" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
        "contacts" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CONTACTS)
        "messages" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING)
        "maps" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MAPS)
        "chrome" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER)
        "gmail" -> Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL)
        else -> null
    }

    /** Media keys go to whatever is playing (YouTube, music apps); volume changes the music stream with the slider shown. */
    private fun media(command: MediaCommand): ActionOutcome {
        val audio = context.getSystemService(AudioManager::class.java)
        val key = when (command) {
            MediaCommand.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            MediaCommand.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaCommand.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaCommand.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaCommand.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            MediaCommand.FORWARD -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            MediaCommand.REWIND -> KeyEvent.KEYCODE_MEDIA_REWIND
            MediaCommand.VOLUME_UP, MediaCommand.VOLUME_DOWN -> {
                val direction = if (command == MediaCommand.VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                repeat(VOLUME_STEPS) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI) }
                return ActionOutcome.Done
            }
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        return ActionOutcome.Done
    }

    private fun navigate(destination: String): ActionOutcome {
        val maps = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(destination)}"))
            .setPackage(GOOGLE_MAPS)
        if (maps.resolveActivity(pm) != null) return start(maps)
        return start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(destination)}")))
    }

    private fun youTube(query: String): ActionOutcome {
        val app = Intent(Intent.ACTION_SEARCH).setPackage(YOUTUBE).putExtra(SearchManager.QUERY, query)
        return try {
            start(app)
        } catch (_: ActivityNotFoundException) {
            start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")))
        }
    }

    private fun whatsApp(number: String, text: String): ActionOutcome {
        val digits = number.filter(Char::isDigit).trimStart('0').let { if (it.length == 10) "91$it" else it }
        val uri = Uri.parse("https://wa.me/$digits" + if (text.isNotEmpty()) "?text=${Uri.encode(text)}" else "")
        val installed = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { pm.getLaunchIntentForPackage(it) != null }
            ?: return ActionOutcome.Failed(ActionErrorCodes.APP_NOT_FOUND)
        return start(Intent(Intent.ACTION_VIEW, uri).setPackage(installed))
    }

    private fun withNumber(name: String, block: (String) -> ActionOutcome): ActionOutcome {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return ActionOutcome.NeedsContacts
        }
        val contacts = mutableListOf<Pair<String, String>>() // display name, number
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            null, null, null,
        )?.use { rows ->
            while (rows.moveToNext()) {
                val display = rows.getString(0) ?: continue
                val number = rows.getString(1) ?: continue
                contacts += display to number
            }
        }
        val match = NameMatcher.best(name, contacts) { it.first }
            ?: return ActionOutcome.Failed(ActionErrorCodes.CONTACT_NOT_FOUND)
        return block(match.second)
    }

    private fun start(intent: Intent): ActionOutcome {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return ActionOutcome.Done
    }

    private companion object {
        const val TAG = "Saathi"
        const val GOOGLE_MAPS = "com.google.android.apps.maps"
        const val YOUTUBE = "com.google.android.youtube"
        /** One spoken "awaaz badhao" moves the music volume by this many steps (of about 15). */
        const val VOLUME_STEPS = 2
    }
}
