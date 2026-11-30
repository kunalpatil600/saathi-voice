package com.saathi.app.screen

import com.saathi.protocol.ProtectedApps
import com.saathi.protocol.ProtectedSites
import com.saathi.protocol.ScreenElement
import com.saathi.protocol.ScreenState
import com.saathi.protocol.SecretCodes
import com.saathi.protocol.SensitiveFields
import java.util.Collections
import java.util.IdentityHashMap

/**
 * A screen reduced to the elements worth showing, numbered in reading order. [elements] keeps the live
 * [UiNode] behind each number, so an action on number N can find the real view again.
 */
class CompressedScreen(
    val observationId: String,
    val elements: Map<Int, UiNode>,
    /** index -> label as shown (after truncation). */
    val labels: Map<Int, String>,
    /** index -> full label; safety checks classify these. */
    val fullLabels: Map<Int, String>,
    val packageName: String?,
    val displayWidth: Int,
    val displayHeight: Int,
    val keyboardVisible: Boolean,
    /** A shown vertical list can still scroll down: there is content not yet seen. */
    val listContinues: Boolean,
    /** Hash of what the screen shows (see [TreeCompressor.stabilityHash]). */
    val stability: Int,
    /** The web site open in the browser in front, from its address bar (or the last one seen there). */
    val pageHost: String? = null,
    /** Windows of money apps or money websites were on screen and left out (split screen, picture-in-picture). */
    val moneyHidden: Boolean = false,
    /** [UiNode.windowId] → the app behind that window. */
    private val windowPackages: Map<Int, String?> = emptyMap(),
) {
    /** The app element [index] belongs to (with split screen, not always the one in front). */
    fun packageOf(index: Int): String? = elements[index]?.let { windowPackages[it.windowId] ?: packageName }

    /** A money website is open in the browser in front: protected like a money app. */
    val moneyPage: Boolean get() = ProtectedSites.isProtected(pageHost)

    /** Where to touch element [index]: the centre of its uncovered part, clipped to the display. */
    fun tapPoint(index: Int): Pair<Int, Int> {
        val n = elements.getValue(index)
        val b = (n.uncovered ?: n.bounds).clippedTo(displayWidth, displayHeight)
        return b.centerX to b.centerY
    }

    /** The element is a password/PIN/OTP field. */
    fun isSensitive(index: Int): Boolean {
        val n = elements[index] ?: return false
        return SensitiveFields.isSensitive(n.password, n.hint, n.text, n.contentDescription, n.viewId, fullLabels[index])
    }

    /**
     * Everything element [index] says, for the confirm check: its label, its own text and description, and the
     * text of the plain views inside it. A web button whose description says "Next" while it shows "Pay ₹5000"
     * comes out as "Next Pay ₹5000", so its label alone can't hide what it does.
     */
    fun riskText(index: Int): String {
        val n = elements[index] ?: return ""
        val parts = LinkedHashSet<String>()
        fun add(s: String?) {
            s?.replace(WHITESPACE, " ")?.trim()?.takeIf { it.isNotEmpty() }?.let(parts::add)
        }
        add(fullLabels[index])
        add(n.text)
        add(n.contentDescription)
        var budget = MAX_RISK_NODES
        fun walk(c: UiNode) {
            // Buttons inside are elements of their own, with their own check.
            if (budget-- <= 0 || c.isActionable) return
            add(c.text)
            add(c.contentDescription)
            c.children.forEach(::walk)
        }
        n.children.forEach(::walk)
        return parts.joinToString(" ").take(MAX_RISK_TEXT)
    }

    private companion object {
        val WHITESPACE = Regex("\\s+")
        const val MAX_RISK_NODES = 60
        const val MAX_RISK_TEXT = 300
    }

    /** The wire form sent to the backend. */
    fun toScreenState(appLabel: String?): ScreenState = ScreenState(
        observationId = observationId,
        packageName = packageName,
        appLabel = appLabel,
        width = displayWidth,
        height = displayHeight,
        keyboardOpen = keyboardVisible,
        listContinues = listContinues,
        protectedApp = ProtectedApps.isProtected(packageName, appLabel) || moneyPage,
        elements = elements.map { (i, n) ->
            val (x, y) = tapPoint(i)
            ScreenElement(
                index = i,
                kind = n.className?.substringAfterLast('.')?.ifEmpty { null } ?: "View",
                label = labels.getValue(i),
                clickable = n.clickable || n.longClickable,
                editable = n.editable,
                scrollable = n.scrollable,
                checked = if (n.checkable) n.checked else null,
                enabled = n.enabled,
                sensitive = n.editable && isSensitive(i),
                moreBelow = n.scrollable && n.moreAfter && !n.horizontal,
                x = x,
                y = y,
            )
        },
    )
}

object TreeCompressor {
    private const val MAX_LABEL = 80

    private class Entry(val node: UiNode, val fullLabel: String) {
        /** What the backend sees: one-time codes hidden ([fullLabel], for the phone's own checks, keeps them). */
        val label = truncate(SecretCodes.mask(fullLabel))
    }

    /**
     * Keeps actionable elements (labelled by their own text, hint, or the text of plain views inside them, which
     * are then "absorbed") and plain views that carry text; drops what is off screen or under another window.
     */
    /**
     * [isMoneyApp] tells money apps by package (the phone also checks app names); [lastHost] is the site last seen
     * in this browser's address bar, for when the bar is scrolled away.
     */
    fun compress(
        s: ScreenSnapshot,
        observationId: String,
        maxElements: Int = 300,
        isMoneyApp: (String?) -> Boolean = { ProtectedApps.isProtected(it) },
        lastHost: String? = null,
    ): CompressedScreen {
        val entries = ArrayList<Entry>()
        val absorbed: MutableSet<UiNode> = Collections.newSetFromMap(IdentityHashMap())
        var pageHost: String? = null
        var moneyHidden = false
        for (root in s.roots) {
            // Status bar and pop-up notifications are not part of the task, and a notification can carry anyone's
            // text (a stranger's message, an OTP). Only when the user pulled the shade down are they on screen.
            if (root.windowId in s.systemWindowIds && !s.activeIsSystem) continue
            val pkg = s.windowPackages[root.windowId] ?: s.packageName
            val host = addressBarHost(root) ?: lastHost.takeIf { pkg == s.packageName }
            if (pkg == s.packageName && host != null) pageHost = host
            // A money app's or money site's window: nothing of it is numbered, so nothing can be read or tapped,
            // whichever window is in front (a bank below WhatsApp in split screen, a wallet in picture-in-picture).
            if (isMoneyApp(pkg) || ProtectedSites.isProtected(host)) {
                moneyHidden = true
                continue
            }
            collect(root, s, entries, absorbed)
        }

        val shown = entries.take(maxElements)
        val elements = LinkedHashMap<Int, UiNode>()
        val labels = LinkedHashMap<Int, String>()
        val fullLabels = LinkedHashMap<Int, String>()
        shown.forEachIndexed { idx, e ->
            elements[idx + 1] = e.node
            labels[idx + 1] = e.label
            fullLabels[idx + 1] = e.fullLabel
        }
        val continues = shown.any { it.node.scrollable && it.node.moreAfter && !it.node.horizontal }
        return CompressedScreen(
            observationId, elements, labels, fullLabels, s.packageName, s.displayWidth, s.displayHeight,
            s.keyboardVisible, continues, stabilityHash(s), pageHost, moneyHidden, s.windowPackages,
        )
    }

    /** View ids of browsers' address bars (Chrome, Edge, Brave; Firefox; Samsung Internet; Opera, others). */
    private val ADDRESS_BARS = listOf(
        "url_bar", "mozac_browser_toolbar_url_view", "location_bar_edit_text", "url_field", "address_bar_edit_text",
        "url_edit_text",
    )

    /** The host in this window's address bar, if it has one that shows an address (not a search being typed). */
    private fun addressBarHost(root: UiNode): String? {
        var budget = MAX_ADDRESS_BAR_NODES
        fun find(n: UiNode): String? {
            if (budget-- <= 0) return null
            val id = n.viewId?.substringAfter(":id/", "")
            if (id != null && id in ADDRESS_BARS) return ProtectedSites.hostFromAddressBar(n.text ?: n.contentDescription)
            return n.children.firstNotNullOfOrNull(::find)
        }
        return find(root)
    }

    private const val MAX_ADDRESS_BAR_NODES = 400

    private fun ownText(n: UiNode): String? =
        n.text?.takeIf { it.isNotBlank() } ?: n.contentDescription?.takeIf { it.isNotBlank() }

    /** On screen = not under a window above, bounds non-empty and intersecting the display. */
    private fun visible(n: UiNode, s: ScreenSnapshot): Boolean {
        if (n.covered) return false
        val b = n.bounds
        if (b.isEmpty) return false
        return b.left < s.displayWidth && b.right > 0 && b.top < s.displayHeight && b.bottom > 0
    }

    private fun collect(n: UiNode, s: ScreenSnapshot, out: MutableList<Entry>, absorbed: MutableSet<UiNode>) {
        if (visible(n, s) && n !in absorbed) {
            val own = ownText(n)
            if (n.isActionable) {
                var label = own ?: n.hint?.takeIf { it.isNotBlank() }
                if (label == null) {
                    val parts = ArrayList<String>()
                    for (c in n.children) gather(c, s, parts, absorbed)
                    label = parts.joinToString(" ")
                }
                out.add(Entry(n, normalize(label)))
            } else if (own != null) {
                out.add(Entry(n, normalize(own)))
            }
        }
        for (c in n.children) collect(c, s, out, absorbed)
    }

    /** Collects text of non-actionable descendants (not crossing actionable ones) and marks them absorbed. */
    private fun gather(n: UiNode, s: ScreenSnapshot, parts: MutableList<String>, absorbed: MutableSet<UiNode>) {
        if (n.isActionable) return
        if (visible(n, s)) {
            ownText(n)?.let {
                parts.add(it)
                absorbed.add(n)
            }
        }
        for (c in n.children) gather(c, s, parts, absorbed)
    }

    /**
     * A hash of what the screen shows, for deciding whether it changed: app windows only (not the status bar
     * clock), no coordinates, digits in short labels as 0 (timers and counters tick on their own), and nothing
     * inside a map, video or camera surface.
     */
    fun stabilityHash(s: ScreenSnapshot): Int {
        var h = 17
        h = 31 * h + (s.packageName?.hashCode() ?: 0)
        h = 31 * h + if (s.keyboardVisible) 1 else 0
        for (root in s.appRoots) h = hashNode(root, s, h)
        return h
    }

    private fun hashNode(n: UiNode, s: ScreenSnapshot, seed: Int): Int {
        if (!visible(n, s) && n.children.isEmpty()) return seed
        var h = seed
        if (visible(n, s)) {
            val own = ownText(n) ?: n.hint
            if (own != null || n.isActionable) {
                h = 31 * h + (n.className?.substringAfterLast('.')?.hashCode() ?: 0)
                h = 31 * h + (own?.let { stableLabel(it) }?.hashCode() ?: 0)
                var flags = 0
                if (n.clickable) flags = flags or 1
                if (n.editable) flags = flags or 2
                if (n.scrollable) flags = flags or 4
                if (n.checked) flags = flags or 8
                if (!n.enabled) flags = flags or 16
                if (n.focused) flags = flags or 32
                if (n.selected) flags = flags or 64
                if (n.moreAfter) flags = flags or 128
                if (n.moreBefore) flags = flags or 256
                h = 31 * h + flags
            }
        }
        if (isSurface(n.className)) return h
        for (c in n.children) h = hashNode(c, s, h)
        return h
    }

    private val DIGIT = Regex("[0-9]")

    private fun stableLabel(raw: String): String {
        val t = normalize(raw)
        return if (t.length <= VOLATILE_LABEL) DIGIT.replace(t, "0") else t
    }

    private const val VOLATILE_LABEL = 16

    /** A view that draws continuously (a map, video or camera surface). */
    fun isSurface(className: String?): Boolean {
        val c = className ?: return false
        val simple = c.substringAfterLast('.')
        return SURFACE_SUFFIXES.any { simple.endsWith(it) } || simple.contains("MapView") || c.contains(".maps.")
    }

    private val SURFACE_SUFFIXES = listOf("SurfaceView", "TextureView", "VideoView", "PlayerView")

    private fun normalize(raw: String): String = raw.replace(Regex("\\s+"), " ").trim().replace('"', '\'')

    /** Cuts to [MAX_LABEL] chars ending in "...", never splitting a surrogate pair. */
    private fun truncate(t: String): String {
        if (t.length <= MAX_LABEL) return t
        var cut = MAX_LABEL - 3
        if (t[cut - 1].isHighSurrogate()) cut--
        return t.take(cut) + "..."
    }
}
