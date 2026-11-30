package com.saathi.app.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import com.saathi.app.screen.Bounds
import com.saathi.app.screen.CompressedScreen
import com.saathi.app.screen.PageText
import com.saathi.app.screen.TapGuard
import com.saathi.app.screen.TreeCompressor
import com.saathi.app.screen.UiNode
import com.saathi.protocol.ActionErrorCodes
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.PointAt
import com.saathi.protocol.PressKey
import com.saathi.protocol.ProtectedApps
import com.saathi.protocol.ReadPage
import com.saathi.protocol.ReadScreen
import com.saathi.protocol.TapRisk
import com.saathi.protocol.ScreenState
import com.saathi.protocol.ScrollDirection
import com.saathi.protocol.ScrollScreen
import com.saathi.protocol.SystemKey
import com.saathi.protocol.TapElement
import com.saathi.protocol.TypeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Result of a screen action: [error] is an [ActionErrorCodes] value or null; [screen] is the screen afterwards.
 * With [ActionErrorCodes.NEEDS_CONFIRMATION], [confirmLabel] is everything the risky button says
 * ([com.saathi.app.screen.CompressedScreen.riskText]), the key [ConfirmGate.allowOnce] needs together with the
 * screen's package and [target].
 */
data class ScreenOutcome(
    val error: String?,
    val screen: ScreenState?,
    val confirmLabel: String? = null,
    /** Where the element is on screen, for the arrow (confirm and [PointAt]). */
    val target: Bounds? = null,
    /** The page's text, for [ReadPage]. */
    val text: String? = null,
    /** With [ActionErrorCodes.NEEDS_CONFIRMATION]: only the hold button may confirm, not a spoken yes ([TapRisk.Level.HOLD]). */
    val holdOnly: Boolean = false,
)

/**
 * Reads the screen and carries out screen actions, enforcing Maya's safety rules on the phone itself,
 * whatever the backend asked:
 *  - money app or money website, in front or beside it (split screen) → never read or worked ([ActionErrorCodes.PROTECTED_APP])
 *  - password/PIN/OTP field → never typed into ([ActionErrorCodes.SENSITIVE_FIELD])
 *  - send/call/delete/pay… button → only after the user's yes on the phone ([ConfirmGate])
 *  - the target element changed since the backend saw it → refused, with the new screen ([ActionErrorCodes.STALE_SCREEN])
 */
class ScreenController(
    private val context: Context,
    val confirmGate: ConfirmGate = ConfirmGate(),
) {
    private val lock = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var current: CompressedScreen? = null
    /** The last read: what a refusal reports, so the backend's next try refers to the screen in front. */
    private var latest: Observation? = null
    /** Each browser's last site seen in its address bar: the bar scrolls away, the bank page stays protected. */
    private val lastHosts = HashMap<String, String>()
    private val appLabels = HashMap<String, String?>()

    suspend fun run(action: DeviceAction): ScreenOutcome = lock.withLock {
        withContext(Dispatchers.Default) {
            val service = MayaAccessibilityService.instance
                ?: return@withContext ScreenOutcome(ActionErrorCodes.NO_SCREEN_ACCESS, null)
            when (action) {
                ReadScreen -> ScreenOutcome(null, observe(service).state)
                is TapElement -> {
                    // One yes, one try: a stale or failed tap uses the grant up too.
                    val grant = confirmGate.take()
                    act(service, action.observationId, action.index) { screen, node, index ->
                        val risk = TapRisk.of(screen.packageName, screen.riskText(index), toggles = node.checkable)
                        if (risk != TapRisk.Level.NONE &&
                            grant?.covers(screen.packageName, screen.riskText(index), node.uncovered ?: node.bounds) != true
                        ) {
                            return@act ActionErrorCodes.NEEDS_CONFIRMATION
                        }
                        val (x, y) = screen.tapPoint(index)
                        if (!OverlayArea.covers(x, y)) {
                            TapPreview.show(x, y) // the ghost finger: the user sees where Maya is about to tap
                            // The checks above were made before the preview; whatever is under the finger now gets the
                            // touch. Read again: the same element (place, words, risk) or no tap at all.
                            val after = observe(service)
                            if (after.state.protectedApp || !TapGuard.stillSame(screen, after.screen, index)) {
                                return@act ActionErrorCodes.STALE_SCREEN
                            }
                        }
                        // A real touch first, as a person would: some apps (Chrome pages) report ACTION_CLICK as done
                        // without running it. The accessibility click is the fallback when the gesture can't be sent.
                        if (tapAt(service, screen, index, action.long) || click(service, node, action.long)) null else ActionErrorCodes.FAILED
                    }
                }
                is TypeText -> act(service, action.observationId, action.index) { screen, node, index ->
                    when {
                        screen.isSensitive(index) -> ActionErrorCodes.SENSITIVE_FIELD
                        !node.editable -> ActionErrorCodes.ELEMENT_NOT_FOUND
                        setText(service, screen, node, index, action.text) -> null
                        else -> ActionErrorCodes.FAILED
                    }
                }
                is ScrollScreen -> scroll(service, action)
                is ReadPage -> readPage(service, action)
                is PointAt -> point(service, action)
                is PressKey -> {
                    val code = if (action.key == SystemKey.BACK) AccessibilityService.GLOBAL_ACTION_BACK else AccessibilityService.GLOBAL_ACTION_HOME
                    val before = observe(service).screen.stability
                    val ok = service.performGlobalAction(code)
                    settle(service, before)
                    ScreenOutcome(if (ok) null else ActionErrorCodes.FAILED, observe(service).state)
                }
                else -> ScreenOutcome(ActionErrorCodes.FAILED, null) // not a screen action
            }
        }
    }

    private class Observation(val screen: CompressedScreen, val state: ScreenState)

    private fun observe(service: MayaAccessibilityService): Observation {
        val metrics = context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val density = context.resources.displayMetrics.density
        val snapshot = AccessibilityTreeReader(service).snapshot(
            metrics.width(), metrics.height(), density, deadline = SystemClock.uptimeMillis() + READ_BUDGET_MS,
        )
        val screen = TreeCompressor.compress(
            snapshot, UUID.randomUUID().toString().take(8),
            isMoneyApp = ::isMoneyApp,
            lastHost = snapshot.packageName?.let(lastHosts::get),
        )
        val pkg = screen.packageName
        if (pkg != null && screen.pageHost != null) lastHosts[pkg] = screen.pageHost
        current = screen
        return Observation(screen, screen.toScreenState(appLabel(screen.packageName))).also { latest = it }
    }

    /** Labels change only with an app update: looked up once per package (a binder call each time otherwise). */
    private fun appLabel(packageName: String?): String? = packageName?.let {
        appLabels.getOrPut(it) {
            runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(it, 0)).toString()
            }.getOrNull()
        }
    }

    /** A money app by its package or its name ("XYZ Bank"). */
    private fun isMoneyApp(packageName: String?): Boolean =
        packageName != null && ProtectedApps.isProtected(packageName, appLabel(packageName))

    /**
     * The checks every element action shares: the backend's screen is still the one in front (else STALE with
     * the new one), the app is not a money app, the element exists. Then [perform] and a settle.
     */
    private suspend fun act(
        service: MayaAccessibilityService,
        observationId: String,
        index: Int,
        perform: suspend (CompressedScreen, UiNode, Int) -> String?,
    ): ScreenOutcome {
        val seen = current?.takeIf { it.observationId == observationId }
        val now = observe(service)
        if (now.state.protectedApp) {
            return ScreenOutcome(ActionErrorCodes.PROTECTED_APP, now.state)
        }
        // Stale = the element the backend meant is not the same any more (moved, relabelled, renumbered, or
        // another app). Changes elsewhere don't count: a playing mini player or a clock rewrites its label
        // every second, and a whole-screen check would then refuse every tap.
        if (seen == null || seen.packageName != now.screen.packageName || !sameElement(seen, now.screen, index)) {
            return ScreenOutcome(ActionErrorCodes.STALE_SCREEN, now.state)
        }
        // Same element: act on the fresh read (same numbering), so bounds are current.
        val screen = now.screen
        val node = screen.elements[index] ?: return ScreenOutcome(ActionErrorCodes.ELEMENT_NOT_FOUND, now.state)
        // The element's own app, not only the one in front: split screen shows two (money windows are never
        // numbered; this holds even if one were).
        if (isMoneyApp(screen.packageOf(index))) return ScreenOutcome(ActionErrorCodes.PROTECTED_APP, now.state)
        val error = perform(screen, node, index)
        if (error == ActionErrorCodes.NEEDS_CONFIRMATION) {
            return ScreenOutcome(
                error, now.state,
                confirmLabel = screen.riskText(index),
                target = node.uncovered ?: node.bounds,
                holdOnly = TapRisk.of(screen.packageName, screen.riskText(index), toggles = node.checkable) == TapRisk.Level.HOLD,
            )
        }
        if (error != null) return ScreenOutcome(error, (latest ?: now).state)
        settle(service, screen.stability)
        return ScreenOutcome(null, observe(service).state)
    }

    /** [PointAt]: nothing is done, only checked and located, so the phone can draw the arrow. */
    private fun point(service: MayaAccessibilityService, action: PointAt): ScreenOutcome {
        val seen = current?.takeIf { it.observationId == action.observationId }
        val now = observe(service)
        if (seen == null || seen.packageName != now.screen.packageName || !sameElement(seen, now.screen, action.index)) {
            return ScreenOutcome(ActionErrorCodes.STALE_SCREEN, now.state)
        }
        val node = now.screen.elements[action.index] ?: return ScreenOutcome(ActionErrorCodes.ELEMENT_NOT_FOUND, now.state)
        return ScreenOutcome(null, now.state, target = node.uncovered ?: node.bounds)
    }

    private fun sameElement(seen: CompressedScreen, now: CompressedScreen, index: Int): Boolean {
        val before = seen.elements[index] ?: return false
        val after = now.elements[index] ?: return false
        return before.className == after.className && before.bounds == after.bounds &&
            seen.fullLabels[index] == now.fullLabels[index]
    }

    private suspend fun scroll(service: MayaAccessibilityService, action: ScrollScreen): ScreenOutcome {
        val now = observe(service)
        if (now.state.protectedApp) {
            return ScreenOutcome(ActionErrorCodes.PROTECTED_APP, now.state)
        }
        val screen = now.screen
        val node = action.index?.let { screen.elements[it] } ?: mainScroller(screen, action.direction)
        // With a money window beside this app, a swipe at the middle of the screen could land in it.
        if (node == null && screen.moneyHidden) return ScreenOutcome(ActionErrorCodes.PROTECTED_APP, now.state)
        val live = node?.let { AccessibilityTreeReader(service).resolve(it) }
        val done = live?.let { scrollNode(it, action.direction) } == true ||
            swipeIn(service, node?.bounds?.let { intArrayOf(it.left, it.top, it.right, it.bottom) }, screen, action.direction)
        settle(service, screen.stability)
        return ScreenOutcome(if (done) null else ActionErrorCodes.FAILED, observe(service).state)
    }

    /**
     * [ReadPage]: the text of every node of the app in front, visible or not (a web page exposes the whole
     * page this way), then scrolls down for lists that only build what is on screen, until a scroll brings
     * nothing new, the page ends, or the text is long enough.
     */
    private suspend fun readPage(service: MayaAccessibilityService, action: ReadPage): ScreenOutcome {
        val first = observe(service)
        if (first.state.protectedApp) {
            return ScreenOutcome(ActionErrorCodes.PROTECTED_APP, first.state)
        }
        val page = PageText(action.maxChars)
        page.add(pageLines(service, first.screen.packageName))
        var last = first
        var scrolls = 0
        while (!page.full && scrolls < action.maxScrolls.coerceIn(0, MAX_PAGE_SCROLLS)) {
            val before = last.screen.stability
            val moved = scroll(service, ScrollScreen(ScrollDirection.DOWN))
            scrolls++
            last = observe(service)
            if (moved.error != null || last.screen.stability == before) break // the end of the page
            if (last.screen.packageName != first.screen.packageName) break
            if (page.add(pageLines(service, last.screen.packageName)) == 0) break
        }
        Log.i(TAG, "read page: ${page.text().length} chars after $scrolls scrolls")
        return ScreenOutcome(null, last.state, text = page.text())
    }

    /** Text of the app windows of [packageName], top to bottom in tree order; never a password field's text. */
    private fun pageLines(service: MayaAccessibilityService, packageName: String?): List<String> {
        val out = ArrayList<String>()
        val deadline = SystemClock.uptimeMillis() + PAGE_READ_MS
        var budget = PAGE_MAX_NODES
        fun walk(n: AccessibilityNodeInfo) {
            if (budget-- <= 0 || SystemClock.uptimeMillis() > deadline) return
            if (!n.isPassword) {
                val text = n.text?.toString()
                val desc = n.contentDescription?.toString()
                if (!text.isNullOrBlank()) out += text
                else if (!desc.isNullOrBlank() && n.childCount == 0) out += desc
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let(::walk)
        }
        for (w in service.windows) {
            if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = w.root ?: continue
            val pkg = root.packageName?.toString()
            if (pkg == AccessibilityTreeReader.OWN_PACKAGE || (packageName != null && pkg != packageName)) continue
            walk(root)
        }
        return out
    }

    /**
     * The list to scroll when none is named: the largest scrollable element in that axis that can still move
     * that way (not a collapsing header that happens to come first), else the largest in that axis.
     */
    private fun mainScroller(screen: CompressedScreen, direction: ScrollDirection): UiNode? {
        val vertical = direction == ScrollDirection.UP || direction == ScrollDirection.DOWN
        val candidates = screen.elements.values.filter { it.scrollable && it.horizontal != vertical }
        fun area(n: UiNode) = (n.bounds.right - n.bounds.left).toLong() * (n.bounds.bottom - n.bounds.top)
        val canMove = candidates.filter {
            if (direction == ScrollDirection.DOWN || direction == ScrollDirection.RIGHT) it.moreAfter else it.moreBefore
        }
        return (canMove.ifEmpty { candidates }).maxByOrNull(::area)
    }

    /** Clicks the element (or its nearest clickable parent) through the accessibility action. */
    private fun click(service: MayaAccessibilityService, node: UiNode, long: Boolean): Boolean {
        val live = AccessibilityTreeReader(service).resolve(node) ?: return false
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        var cur: AccessibilityNodeInfo? = live
        repeat(CLICK_PARENT_DEPTH + 1) {
            val n = cur ?: return false
            if (n.isEnabled && (if (long) n.isLongClickable else n.isClickable)) {
                return n.isVisibleToUser && n.performAction(action)
            }
            cur = n.parent
        }
        return false
    }

    private suspend fun tapAt(service: MayaAccessibilityService, screen: CompressedScreen, index: Int, long: Boolean): Boolean {
        val (x, y) = screen.tapPoint(index)
        if (OverlayArea.covers(x, y)) return false // Maya's own card is on top there: use the accessibility click
        val ms = if (long) LONG_PRESS_MS else TAP_MS
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        return gesture(service, GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(), ms)
    }

    /** ACTION_SET_TEXT on the field; else tap it and set the text of whatever took focus, if that is the same field. */
    /**
     * Types [text] into the field, and checks that it really landed: some apps (Compose fields such as
     * Google Messages) answer "done" to ACTION_SET_TEXT and show nothing. Tries, in order:
     *  1. ACTION_SET_TEXT on the field;
     *  2. tap the field like a person, then ACTION_SET_TEXT on whatever took the focus (if it is that field);
     *  3. Android 13+: type through the accessibility input method, as a keyboard would.
     */
    private suspend fun setText(service: MayaAccessibilityService, screen: CompressedScreen, node: UiNode, index: Int, text: String): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val live = AccessibilityTreeReader(service).resolve(node)
        if (live != null && !live.isPassword && live.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) && landed(live, text)) return true
        if (!tapAt(service, screen, index, long = false) && !click(service, node, long = false)) return false
        delay(FOCUS_MS)
        val focused = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (focused.isPassword || !focused.isEditable || focused.packageName?.toString() == AccessibilityTreeReader.OWN_PACKAGE) return false
        val r = android.graphics.Rect().also(focused::getBoundsInScreen)
        val b = node.bounds
        if (r.right <= b.left || b.right <= r.left || r.bottom <= b.top || b.bottom <= r.top) return false
        if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) && landed(focused, text)) return true
        if (typeAsKeyboard(service, text)) {
            delay(FOCUS_MS)
            return landed(focused, text)
        }
        return false
    }

    /** The field now shows [text] (allowing for apps that reformat, e.g. spaces in numbers). */
    private fun landed(field: AccessibilityNodeInfo, text: String): Boolean {
        field.refresh()
        val now = field.text?.toString().orEmpty().filterNot(Char::isWhitespace)
        return now.isNotEmpty() && now.contains(text.filterNot(Char::isWhitespace).take(LANDED_PREFIX))
    }

    /** Android 13+: the accessibility input method types into the focused field, replacing what is there. */
    private fun typeAsKeyboard(service: MayaAccessibilityService, text: String): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return false
        val connection = service.inputMethod?.currentInputConnection ?: return false
        connection.performContextMenuAction(android.R.id.selectAll)
        connection.commitText(text, 1, null)
        return true
    }

    private fun scrollNode(live: AccessibilityNodeInfo, direction: ScrollDirection): Boolean {
        val directional = when (direction) {
            ScrollDirection.UP -> AccessibilityAction.ACTION_SCROLL_UP
            ScrollDirection.DOWN -> AccessibilityAction.ACTION_SCROLL_DOWN
            ScrollDirection.LEFT -> AccessibilityAction.ACTION_SCROLL_LEFT
            ScrollDirection.RIGHT -> AccessibilityAction.ACTION_SCROLL_RIGHT
        }
        if (directional in live.actionList) return live.performAction(directional.id)
        // Up/down without a directional action: swipe instead. A generic "scroll forward" on a list whose
        // direction we only guessed can page a tab pager sideways (YouTube, Instagram).
        if (direction == ScrollDirection.UP || direction == ScrollDirection.DOWN) return false
        val generic = if (direction == ScrollDirection.DOWN || direction == ScrollDirection.RIGHT) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        return live.performAction(generic)
    }

    /** A swipe over the middle 60% of [box] (or the screen); "down" reveals content further down, so the finger moves up. */
    private suspend fun swipeIn(service: MayaAccessibilityService, box: IntArray?, screen: CompressedScreen, direction: ScrollDirection): Boolean {
        val l = maxOf(box?.get(0) ?: 0, 0)
        val t = maxOf(box?.get(1) ?: 0, 0)
        val r = minOf(box?.get(2) ?: screen.displayWidth, screen.displayWidth)
        val b = minOf(box?.get(3) ?: screen.displayHeight, screen.displayHeight)
        if (r <= l || b <= t) return false
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        val dx = (r - l) * 0.3f
        val dy = (b - t) * 0.3f
        val (x1, y1, x2, y2) = when (direction) {
            ScrollDirection.DOWN -> listOf(cx, cy + dy, cx, cy - dy)
            ScrollDirection.UP -> listOf(cx, cy - dy, cx, cy + dy)
            ScrollDirection.RIGHT -> listOf(cx + dx, cy, cx - dx, cy)
            ScrollDirection.LEFT -> listOf(cx - dx, cy, cx + dx, cy)
        }
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        return gesture(service, GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, SWIPE_MS)).build(), SWIPE_MS)
    }

    /** Dispatches a gesture and waits for its result; a callback that never comes counts as failure. */
    private suspend fun gesture(service: MayaAccessibilityService, g: GestureDescription, ms: Long): Boolean =
        withTimeoutOrNull(ms + GESTURE_SLACK_MS) {
            suspendCancellableCoroutine { cont ->
                val accepted = service.dispatchGesture(
                    g,
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    mainHandler,
                )
                if (!accepted && cont.isActive) cont.resume(false)
            }
        } ?: false

    /**
     * Waits until the screen has changed from [before] and then held still for two reads, or a short time when
     * nothing changes (some actions change nothing visible), capped at [SETTLE_CAP_MS].
     */
    private suspend fun settle(service: MayaAccessibilityService, before: Int) {
        val start = SystemClock.uptimeMillis()
        var last = before
        var still = 0
        var changed = false
        while (SystemClock.uptimeMillis() - start < SETTLE_CAP_MS) {
            delay(SETTLE_POLL_MS)
            val h = runCatching { observe(service).screen.stability }.getOrElse { Log.w(TAG, "settle read failed", it); return }
            if (h != before) changed = true
            if (h == last) still++ else still = 0
            last = h
            if (changed && still >= 2) return
            if (!changed && SystemClock.uptimeMillis() - start >= NO_CHANGE_WAIT_MS) return
        }
    }

    private companion object {
        const val TAG = "Saathi"
        const val READ_BUDGET_MS = 1_500L
        /** [ReadPage] limits: scrolls, nodes and time per read. */
        const val MAX_PAGE_SCROLLS = 15
        const val PAGE_MAX_NODES = 8_000
        const val PAGE_READ_MS = 2_500L
        const val CLICK_PARENT_DEPTH = 3
        const val TAP_MS = 50L
        const val LONG_PRESS_MS = 600L
        const val SWIPE_MS = 300L
        /** Time for a tapped field to take the focus (and the keyboard to attach). */
        const val FOCUS_MS = 300L
        /** How much of the typed text must show in the field to count as typed. */
        const val LANDED_PREFIX = 20
        const val GESTURE_SLACK_MS = 1_000L
        const val SETTLE_POLL_MS = 150L
        const val SETTLE_CAP_MS = 3_000L
        const val NO_CHANGE_WAIT_MS = 800L
    }
}
