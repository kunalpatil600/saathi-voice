package com.saathi.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What the phone sees on screen, as a numbered list of elements.
 * Element numbers are valid only for this [observationId]: actions name both, and the phone refuses an
 * action on a screen that has changed since.
 */
@Serializable
data class ScreenState(
    val observationId: String,
    val packageName: String?,
    val appLabel: String? = null,
    val width: Int,
    val height: Int,
    val keyboardOpen: Boolean = false,
    /** A list on screen goes on below what is shown: scroll to see the rest. */
    val listContinues: Boolean = false,
    /** The app in front is a money app ([ProtectedApps]): nothing may be done inside it. */
    val protectedApp: Boolean = false,
    val elements: List<ScreenElement>,
)

@Serializable
data class ScreenElement(
    val index: Int,
    /** Short class name: Button, TextView, EditText, ImageView, … */
    val kind: String,
    val label: String,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    /** null when not a checkbox/switch. */
    val checked: Boolean? = null,
    val enabled: Boolean = true,
    /** A password/PIN/OTP field: Maya never types here ([SensitiveFields]). */
    val sensitive: Boolean = false,
    val moreBelow: Boolean = false,
    val x: Int,
    val y: Int,
)

/** Longest label [render] shows; the phone already cuts labels shorter, this guards against any other client. */
private const val MAX_RENDERED_LABEL = 300

/**
 * Text that came from the screen or a web page (written by apps, websites, other people), made safe to put in
 * the model's prompt: angle brackets can't open or close the prompt's `<screen_content>`/`<page_text>` tags.
 */
fun untrustedText(text: String): String = text.replace('<', '‹').replace('>', '›')

/**
 * One element label for [render]: a single line, quotes escaped, so a label can never end its own quotes and
 * pose as further elements (`x"\n[7] Button "OK" clickable`).
 */
internal fun quoteLabel(label: String): String =
    untrustedText(label.take(MAX_RENDERED_LABEL))
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace(Regex("[\\r\\n\\u0085\\u2028\\u2029]+"), " ")

/** The screen as compact text for the model, one element per line. */
fun ScreenState.render(): String = buildString {
    append("app: ").append(untrustedText(appLabel ?: packageName ?: "unknown").replace('\n', ' '))
    if (appLabel != null && packageName != null) append(" (").append(packageName).append(')')
    append(" | screen ").append(width).append('x').append(height)
    if (keyboardOpen) append(" | keyboard open")
    if (listContinues) append(" | list continues below: scroll to see the rest")
    if (protectedApp) append(" | MONEY APP: look only, do not act")
    for (e in elements) {
        append("\n[").append(e.index).append("] ").append(quoteLabel(e.kind)).append(" \"").append(quoteLabel(e.label)).append('"')
        if (e.clickable) append(" clickable")
        if (e.editable) append(" editable")
        if (e.scrollable) append(" scrollable")
        if (e.moreBelow) append(" more-below")
        e.checked?.let { append(if (it) " checked" else " unchecked") }
        if (!e.enabled) append(" disabled")
        if (e.sensitive) append(" secret-field")
    }
}

/** Read the current screen. */
@Serializable
@SerialName("read_screen")
data object ReadScreen : DeviceAction

/**
 * Read all the text of the page in front, not only what is on screen: the phone collects the text of the
 * whole page (web pages expose it all) and scrolls down at most [maxScrolls] times for lists that load as
 * they scroll. The text comes back in [ActionResult.text], at most [maxChars] characters; the screen is the
 * one at the end. Refused in money apps, like every screen action.
 */
@Serializable
@SerialName("read_page")
data class ReadPage(val maxScrolls: Int = 8, val maxChars: Int = 12_000) : DeviceAction

/** Tap element [index] of observation [observationId]. */
@Serializable
@SerialName("tap")
data class TapElement(val observationId: String, val index: Int, val long: Boolean = false) : DeviceAction

/** Replace the text of editable element [index] with [text]. Refused on secret fields. */
@Serializable
@SerialName("type")
data class TypeText(val observationId: String, val index: Int, val text: String) : DeviceAction

/** Scroll the screen (or scrollable element [index]) so content further [direction] comes into view. */
@Serializable
@SerialName("scroll")
data class ScrollScreen(val direction: ScrollDirection, val observationId: String? = null, val index: Int? = null) : DeviceAction

@Serializable
enum class ScrollDirection {
    @SerialName("down") DOWN,
    @SerialName("up") UP,
    @SerialName("left") LEFT,
    @SerialName("right") RIGHT,
}

/**
 * Point at element [index] for the user to press themselves (an arrow and a ring on screen), with
 * [text] as the instruction. Nothing is tapped. Used for what Maya may not do, e.g. typing a PIN.
 */
@Serializable
@SerialName("point")
data class PointAt(val observationId: String, val index: Int, val text: String) : DeviceAction

/** System keys. */
@Serializable
@SerialName("key")
data class PressKey(val key: SystemKey) : DeviceAction

@Serializable
enum class SystemKey {
    @SerialName("back") BACK,
    @SerialName("home") HOME,
}
