package com.saathi.app.device

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.saathi.app.screen.Bounds
import com.saathi.app.voice.ConfirmUi
import com.saathi.app.voice.VoiceController
import com.saathi.app.voice.VoicePhase
import com.saathi.app.voice.VoiceUiState
import com.saathi.protocol.MayaState
import com.saathi.protocol.TaskOutcome
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Where Maya's touchable windows are on screen, so taps aimed underneath them use an accessibility click instead. */
object OverlayArea {
    internal val rects = java.util.concurrent.ConcurrentHashMap<String, Rect>()

    fun covers(x: Int, y: Int): Boolean = rects.values.any { it.contains(x, y) }
}

/**
 * The ghost finger (design: TaskSteps): just before Maya taps, the overlay shows a fingertip ripple
 * at that point, so the user sees where she is pressing. The tap waits [LEAD_MS] for it.
 */
object TapPreview {
    @Volatile
    internal var listener: ((Int, Int) -> Unit)? = null

    suspend fun show(x: Int, y: Int) {
        val show = listener ?: return
        show(x, y)
        delay(LEAD_MS)
    }

    private const val LEAD_MS = 450L
}

/**
 * Maya on top of other apps while she works there, in the Saathi design (PresenceEdge,
 * TaskSteps, HoldToConfirm):
 *
 * - **Edge glow**: a ring around the whole screen in the state colour, breathing (saffron = doing,
 *   violet = thinking, lotus = listening, leaf = done for 2.5 s). Never on while Maya is idle.
 * - **Status pill**: ink → plum capsule at the top with Maya's current line and Stop (safety rule 4).
 * - **Arrow**: a pulsing ring and a bobbing arrow on the button Maya asks about (confirm) or wants
 *   the user to press themselves.
 * - **Confirm card**: the question, a hold-to-confirm Yes (1.2 s) and an equal No, placed on the side
 *   of the screen away from the button.
 * - **Ghost finger**: a ripple where Maya is about to tap ([TapPreview]).
 *
 * Two accessibility-overlay windows (no "draw over apps" permission): a full-screen one that never
 * takes touches (glow, arrow, finger) and a small touchable one (pill and card).
 */
class MayaOverlay(
    private val service: AccessibilityService,
    private val voice: VoiceController,
    /** True while a Saathi screen is in front: no bubble then (the big talk button is right there). */
    private val appVisible: kotlinx.coroutines.flow.StateFlow<Boolean>,
) {

    /** [answer]: Maya's final words after a task, on a card that stays until read (a job description can be long). */
    private data class Card(val line: String, val confirm: ConfirmUi?, val canStop: Boolean, val atBottom: Boolean, val answer: Boolean = false)

    private val scope = MainScope()
    private val main = Handler(Looper.getMainLooper())
    private val windows = service.getSystemService(WindowManager::class.java)
    private val effects = EffectsView(service)
    private var card: View? = null
    private var shownCard: Card? = null
    private var doneUntil = 0L
    private var hadTask = false
    private var answer: String? = null
    private var answerUntil = 0L
    private var bubble: Bubble? = null

    fun start() {
        try {
            windows.addView(effects, effectsParams())
        } catch (e: RuntimeException) {
            Log.w(TAG, "effects layer not shown", e)
        }
        TapPreview.listener = { x, y -> main.post { effects.ripple(x, y) } }
        scope.launch { voice.state.collect(::render) }
        scope.launch { appVisible.collect { render(voice.state.value) } }
    }

    fun close() {
        TapPreview.listener = null
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        removeCard()
        showBubble(null)
        runCatching { windows.removeViewImmediate(effects) }
    }

    private fun render(state: VoiceUiState) {
        val busy = state.task != null || state.confirm != null || state.pointer != null
        if (hadTask && state.task == null && state.lastOutcome == TaskOutcome.DONE) {
            doneUntil = SystemClock.uptimeMillis() + DONE_GLOW_MS
            main.postDelayed({ render(voice.state.value) }, DONE_GLOW_MS + 50)
        }
        // A task just ended: keep its last line on screen long enough to read it, in whatever app is in front.
        if (hadTask && state.task == null && state.lastOutcome != TaskOutcome.STOPPED && !state.reply.isNullOrBlank()) {
            answer = state.reply
            val ms = (ANSWER_BASE_MS + state.reply.length * ANSWER_MS_PER_CHAR).coerceIn(ANSWER_MIN_MS, ANSWER_MAX_MS)
            answerUntil = SystemClock.uptimeMillis() + ms
            main.postDelayed({ render(voice.state.value) }, ms + 50)
        }
        // A new request replaces the old answer.
        if (state.phase == VoicePhase.LISTENING || state.task != null) answer = null
        hadTask = state.task != null
        val doneGlow = !busy && SystemClock.uptimeMillis() < doneUntil

        effects.look = when {
            doneGlow -> EdgeLook.DONE
            !busy -> null
            state.phase == VoicePhase.LISTENING -> EdgeLook.LISTENING
            state.confirm != null || state.pointer != null -> EdgeLook.ASKING
            state.mayaState == MayaState.THINKING || state.phase == VoicePhase.THINKING -> EdgeLook.THINKING
            else -> EdgeLook.DOING
        }
        val target = state.confirm?.target ?: state.pointer?.target
        effects.pointer = target
        effects.invalidate()

        val showAnswer = answer?.takeIf { !busy && !appVisible.value && SystemClock.uptimeMillis() < answerUntil }
        val next = if (showAnswer != null) {
            Card(line = showAnswer, confirm = null, canStop = false, atBottom = false, answer = true)
        } else if (!busy) {
            null
        } else {
            Card(
                line = state.pointer?.text ?: state.reply ?: state.task?.title ?: "माया",
                confirm = state.confirm,
                canStop = state.task != null,
                atBottom = target != null && target.centerY < service.resources.displayMetrics.heightPixels / 2,
            )
        }
        if (next != shownCard) showCard(next)

        // The floating lotus (PresenceEdge): tap to talk from any app, for when "Hey Maya" is drowned out.
        showBubble(if (next == null && !appVisible.value && state.phase != VoicePhase.OFF) state.phase else null)
    }

    private fun showBubble(phase: VoicePhase?) {
        if (phase == null) {
            bubble?.let { runCatching { windows.removeViewImmediate(it) } }
            bubble = null
            OverlayArea.rects.remove(BUBBLE)
            return
        }
        bubble?.let { it.phase = phase; it.invalidate(); return }
        val view = Bubble(service) { voice.talkPressed() }.apply { this.phase = phase }
        val size = dp(BUBBLE_DP)
        val (x, y) = savedBubbleSpot(size)
        val params = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        try {
            windows.addView(view, params)
            bubble = view
            makeDraggable(view, params)
            markBubble(params)
        } catch (e: RuntimeException) {
            Log.w(TAG, "bubble not shown", e)
        }
    }

    /**
     * Drag the lotus anywhere; on release it snaps to the nearest screen edge (left, right, top or bottom)
     * and stays there next time. A touch that hardly moves is a tap: talk to Maya.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(view: Bubble, params: WindowManager.LayoutParams) {
        val slop = android.view.ViewConfiguration.get(service).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y; dragging = false
                    view.held = true; view.invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && dx * dx + dy * dy > slop * slop) dragging = true
                    if (dragging) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        runCatching { windows.updateViewLayout(view, params) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    view.held = false; view.invalidate()
                    if (dragging) snapToEdge(view, params) else view.performClick()
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.held = false; view.invalidate()
                    if (dragging) snapToEdge(view, params)
                }
            }
            true
        }
    }

    private fun snapToEdge(view: View, params: WindowManager.LayoutParams) {
        val metrics = service.resources.displayMetrics
        val size = params.width
        val margin = dp(6)
        val top = dp(48) // clear of the status bar
        val bottom = metrics.heightPixels - size - dp(56) // clear of the navigation bar
        val right = metrics.widthPixels - size - margin
        val x = params.x.coerceIn(margin, right)
        val y = params.y.coerceIn(top, bottom)
        // Nearest edge wins.
        val distances = mapOf("left" to x - margin, "right" to right - x, "top" to y - top, "bottom" to bottom - y)
        val (toX, toY) = when (distances.minBy { it.value }.key) {
            "left" -> margin to y
            "right" -> right to y
            "top" -> x to top
            else -> x to bottom
        }
        val fromX = params.x
        val fromY = params.y
        ValueAnimator.ofFloat(0f, 1f).setDuration(SNAP_MS).apply {
            interpolator = android.view.animation.OvershootInterpolator(1.2f) // ease-spring from the tokens
            addUpdateListener {
                val f = it.animatedValue as Float
                params.x = (fromX + (toX - fromX) * f).toInt()
                params.y = (fromY + (toY - fromY) * f).toInt()
                runCatching { windows.updateViewLayout(view, params) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    params.x = toX; params.y = toY
                    runCatching { windows.updateViewLayout(view, params) }
                    markBubble(params)
                    prefs.edit()
                        .putFloat(KEY_BUBBLE_X, toX / metrics.widthPixels.toFloat())
                        .putFloat(KEY_BUBBLE_Y, toY / metrics.heightPixels.toFloat())
                        .apply()
                }
            })
            start()
        }
    }

    /** Where the user last left the bubble (as screen fractions), else the right edge a little above middle. */
    private fun savedBubbleSpot(size: Int): Pair<Int, Int> {
        val metrics = service.resources.displayMetrics
        val fx = prefs.getFloat(KEY_BUBBLE_X, -1f)
        val fy = prefs.getFloat(KEY_BUBBLE_Y, -1f)
        if (fx < 0 || fy < 0) return (metrics.widthPixels - size - dp(6)) to (metrics.heightPixels * 0.42f).toInt()
        return (fx * metrics.widthPixels).toInt().coerceIn(0, metrics.widthPixels - size) to
            (fy * metrics.heightPixels).toInt().coerceIn(dp(48), metrics.heightPixels - size - dp(56))
    }

    private fun markBubble(params: WindowManager.LayoutParams) {
        OverlayArea.rects[BUBBLE] = Rect(params.x, params.y, params.x + params.width, params.y + params.height)
    }

    private val prefs by lazy { service.getSharedPreferences("saathi_overlay", Context.MODE_PRIVATE) }

    private fun showCard(model: Card?) {
        removeCard()
        shownCard = model
        if (model == null) return
        val view = buildCard(model)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = if (model.atBottom) Gravity.BOTTOM else Gravity.TOP
            y = dp(if (model.atBottom) 40 else 36) // clear of the status bar / navigation bar
        }
        try {
            windows.addView(view, params)
            card = view
            view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                val at = IntArray(2).also { v.getLocationOnScreen(it) }
                OverlayArea.rects[CARD] = Rect(at[0], at[1], at[0] + v.width, at[1] + v.height)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "card not shown", e)
        }
    }

    private fun removeCard() {
        card?.let { runCatching { windows.removeViewImmediate(it) } }
        card = null
        shownCard = null
        OverlayArea.rects.remove(CARD)
    }

    private fun buildCard(model: Card): View = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), 0, dp(12), 0)
        if (model.answer) {
            addView(answerCard(model.line))
            return@apply
        }
        addView(pill(model))
        model.confirm?.let { addView(confirmCard(it), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }) }
    }

    /** Ink → plum capsule: a small orb, Maya's line, Talk and Stop. */
    private fun pill(model: Card): View = LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(8), dp(8), dp(8))
        background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(INK, PLUM)).apply { cornerRadius = dp(40).toFloat() }
        addView(View(service).apply { background = orbDrawable() }, LinearLayout.LayoutParams(dp(36), dp(36)))
        addView(
            text(model.line, 17f, GROUND, bold = true).apply { maxLines = 2; setPadding(dp(10), 0, dp(8), 0) },
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        if (model.canStop) {
            // Talk while Maya works ("ruko, dusra wala kholo", "instagram kholo"): the floating bubble is hidden
            // under the pill, and "Hey Maya" is easily drowned out by a playing video.
            addView(
                TextView(service).apply {
                    text = "बोलें"
                    gravity = Gravity.CENTER
                    setTextColor(GROUND)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(14), 0, dp(14), 0)
                    minHeight = dp(48)
                    background = GradientDrawable().apply { setColor(Color.TRANSPARENT); setStroke(dp(2), GROUND); cornerRadius = dp(24).toFloat() }
                    contentDescription = "बोलें · Talk"
                    setOnClickListener { voice.talkPressed() }
                },
                LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(8) },
            )
            addView(
                TextView(service).apply {
                    text = "रोकें · Stop"
                    gravity = Gravity.CENTER
                    setTextColor(INK)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(16), 0, dp(16), 0)
                    minHeight = dp(48)
                    background = GradientDrawable().apply { setColor(CLAY_TINT); cornerRadius = dp(24).toFloat() }
                    contentDescription = "रोकें · Stop"
                    setOnClickListener { voice.stopTask() }
                },
                LinearLayout.LayoutParams(-2, dp(48)),
            )
        }
    }

    /** Maya's answer: the orb, the text (scrolls when long, up to half the screen), and Close. */
    private fun answerCard(line: String): View = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(12))
        background = GradientDrawable().apply {
            setColor(SURFACE)
            cornerRadius = dp(24).toFloat()
            setStroke(dp(2), PLUM)
        }
        addView(
            LinearLayout(service).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(View(service).apply { background = orbDrawable() }, LinearLayout.LayoutParams(dp(28), dp(28)))
                addView(text("माया", 16f, PLUM, bold = true).apply { setPadding(dp(8), 0, 0, 0) })
            },
        )
        val maxHeight = service.resources.displayMetrics.heightPixels / 2
        addView(
            object : ScrollView(service) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                    super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST))
            }.apply {
                isVerticalScrollBarEnabled = true
                addView(text(line, 18f, INK).apply { setLineSpacing(0f, 1.2f); setTextIsSelectable(false) })
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) },
        )
        addView(
            TextView(service).apply {
                text = "बंद करें · Close"
                gravity = Gravity.CENTER
                setTextColor(INK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = Typeface.DEFAULT_BOLD
                minHeight = dp(48)
                background = GradientDrawable().apply { setColor(SAFFRON_TINT); cornerRadius = dp(24).toFloat() }
                contentDescription = "बंद करें · Close"
                setOnClickListener {
                    answer = null
                    render(voice.state.value)
                }
            },
            LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) },
        )
    }

    /** The question, hold-to-confirm Yes, and an equal No (never red: stopping must feel as safe as going). */
    private fun confirmCard(confirm: ConfirmUi): View = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = GradientDrawable().apply {
            setColor(SURFACE)
            cornerRadius = dp(24).toFloat()
            setStroke(dp(2), SAFFRON)
        }
        addView(text(confirm.main, 20f, INK, bold = true))
        confirm.echo?.let { addView(text(it, 14f, INK_MUTED)) }
        addView(
            HoldButton(service, "हाँ · दबाए रखें", "Yes · hold") { voice.confirmAnswer(true) },
            LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(14) },
        )
        addView(
            TextView(service).apply {
                text = "नहीं · No"
                gravity = Gravity.CENTER
                setTextColor(INK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply { setColor(SURFACE); cornerRadius = dp(32).toFloat(); setStroke(dp(2), INK) }
                contentDescription = "नहीं · No"
                setOnClickListener { voice.confirmAnswer(false) }
            },
            LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(10) },
        )
    }

    private fun orbDrawable() = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        gradientType = GradientDrawable.RADIAL_GRADIENT
        gradientRadius = dp(18).toFloat()
        colors = intArrayOf(SAFFRON_TINT, SAFFRON)
        setStroke(dp(2), GROUND)
    }

    private fun text(value: String, sizeSp: Float, color: Int, bold: Boolean = false) = TextView(service).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun effectsParams() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun dp(value: Int) = (value * service.resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "SaathiOverlay"
        private const val DONE_GLOW_MS = 2_500L
        /** How long an answer stays: a base plus reading time per character, within these bounds. */
        private const val ANSWER_BASE_MS = 4_000L
        private const val ANSWER_MS_PER_CHAR = 80L
        private const val ANSWER_MIN_MS = 6_000L
        private const val ANSWER_MAX_MS = 120_000L
        private const val CARD = "card"
        private const val BUBBLE_DP = 72
        private const val SNAP_MS = 350L
        private const val KEY_BUBBLE_X = "bubble_x"
        private const val KEY_BUBBLE_Y = "bubble_y"
        private const val BUBBLE = "bubble"

        // Saathi design tokens (Sunlight theme).
        internal const val INK = 0xFF22163A.toInt()
        internal const val INK_MUTED = 0xFF5B4B73.toInt()
        internal const val GROUND = 0xFFFFF8EE.toInt()
        internal const val SURFACE = 0xFFFFFFFF.toInt()
        internal const val PLUM = 0xFF7A1F8C.toInt()
        internal const val SAFFRON = 0xFFFF9933.toInt()
        internal const val SAFFRON_TINT = 0xFFFFE2C2.toInt()
        internal const val LOTUS = 0xFFC2306E.toInt()
        internal const val VIOLET = 0xFF4B2E83.toInt()
        internal const val LEAF = 0xFF1F7A1F.toInt()
        internal const val LEAF_LIGHT = 0xFF6FCF6F.toInt()
        internal const val SAFFRON_DEEP = 0xFFF2731D.toInt()
        internal const val CLAY_TINT = 0xFFFBDBD0.toInt()
    }
}

/**
 * How the edge glows in each state (Saathi design tokens): the colours that run around the screen, how
 * fast they turn (0 = still) and how fast the brightness breathes.
 */
internal enum class EdgeLook(val colors: IntArray, val spinMs: Long, val breathMs: Long) {
    /** Maya is working the phone: the signature saffron → lotus → plum → violet, turning steadily. */
    DOING(intArrayOf(MayaOverlay.SAFFRON, MayaOverlay.LOTUS, MayaOverlay.PLUM, MayaOverlay.VIOLET, MayaOverlay.SAFFRON), 3_000L, 4_000L),
    /** Waiting for Claude: cool violet and plum, turning slowly. */
    THINKING(intArrayOf(MayaOverlay.VIOLET, MayaOverlay.PLUM, MayaOverlay.LOTUS, MayaOverlay.VIOLET), 6_000L, 2_400L),
    /** The microphone is open: lotus with a little saffron, quick breath like a voice. */
    LISTENING(intArrayOf(MayaOverlay.LOTUS, MayaOverlay.SAFFRON, MayaOverlay.LOTUS, MayaOverlay.PLUM, MayaOverlay.LOTUS), 2_000L, 1_100L),
    /** A question for the user (confirm card, arrow): warm saffron, calm. */
    ASKING(intArrayOf(MayaOverlay.SAFFRON, MayaOverlay.SAFFRON_TINT, MayaOverlay.SAFFRON, MayaOverlay.SAFFRON_DEEP, MayaOverlay.SAFFRON), 5_000L, 1_800L),
    /** Done: leaf green, still, for 2.5 s. */
    DONE(intArrayOf(MayaOverlay.LEAF, MayaOverlay.LEAF_LIGHT, MayaOverlay.LEAF, MayaOverlay.LEAF_LIGHT, MayaOverlay.LEAF), 0L, 2_500L),
}

/** Full-screen layer that never takes touches: edge glow, arrow + ring, ghost-finger ripples. */
@SuppressLint("ViewConstructor")
private class EffectsView(context: Context) : View(context) {

    /** How the edge glows, or null for no glow. */
    var look: EdgeLook? = null
    /** Screen bounds of the element to point at. */
    var pointer: Bounds? = null

    private class Ripple(val x: Float, val y: Float, val start: Long)

    private val ripples = mutableListOf<Ripple>()
    private val density = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arrow = Path()
    private val at = IntArray(2)
    private val box = RectF()

    fun ripple(x: Int, y: Int) {
        ripples += Ripple(x.toFloat(), y.toFloat(), SystemClock.uptimeMillis())
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        getLocationOnScreen(at) // our bounds are screen coordinates; shift by where this window starts
        canvas.translate(-at[0].toFloat(), -at[1].toFloat())
        var animating = false
        look?.let { drawEdge(canvas, it, now); animating = true }
        pointer?.let { drawPointer(canvas, it, now); animating = true }
        ripples.removeAll { now - it.start > RIPPLE_MS }
        for (r in ripples) drawRipple(canvas, r, now)
        if (ripples.isNotEmpty()) animating = true
        if (animating) postInvalidateOnAnimation()
    }

    /**
     * PresenceEdge: a bright ring hugging the screen's rounded corners, with a soft inner glow. The
     * colours run around the edge as a gradient (the signature saffron → lotus → plum → violet while Maya
     * works), turning at the look's speed and breathing in brightness.
     */
    private fun drawEdge(canvas: Canvas, look: EdgeLook, now: Long) {
        val breath = 0.7f + 0.3f * (0.5f - 0.5f * cos(2 * PI * (now % look.breathMs) / look.breathMs).toFloat())
        val left = at[0].toFloat()
        val top = at[1].toFloat()
        val right = left + width
        val bottom = top + height
        val cx = (left + right) / 2
        val cy = (top + bottom) / 2
        val shader = sweep ?: SweepGradient(cx, cy, look.colors, null).also { sweep = it }
        val angle = if (look.spinMs > 0) (now % look.spinMs) * 360f / look.spinMs else 0f
        spin.setRotate(angle, cx, cy)
        shader.setLocalMatrix(spin)
        stroke.shader = shader
        val radius = cornerRadius()
        // Outer bright ring, then wider and fainter strokes inward: the glow.
        for (i in 0 until GLOW_LAYERS) {
            val sw = (if (i == 0) 6f else 6f + i * 9f) * density
            stroke.strokeWidth = sw
            stroke.alpha = ((if (i == 0) 255 else 95 - i * 14) * breath).toInt().coerceIn(0, 255)
            box.set(left + sw / 2, top + sw / 2, right - sw / 2, bottom - sw / 2)
            canvas.drawRoundRect(box, radius, radius, stroke)
        }
        stroke.shader = null
    }

    /** The colours belong to the look; a new look needs a new gradient. */
    private var drawnLook: EdgeLook? = null
    private var sweep: SweepGradient? = null
        get() = field.takeIf { drawnLook == look }.also { if (it == null) drawnLook = look }
    private val spin = android.graphics.Matrix()

    /** The phone's own screen corner radius when it reports one (Android 12+), so the ring follows the glass. */
    private fun cornerRadius(): Float {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            rootWindowInsets?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius?.let { if (it > 0) return it.toFloat() }
        }
        return 32 * density
    }

    /** A pulsing saffron ring around the element and an arrow bobbing towards it. */
    private fun drawPointer(canvas: Canvas, b: Bounds, now: Long) {
        val t = (now % 1_200L) / 1_200f
        val pad = 8 * density
        box.set(b.left - pad, b.top - pad, b.right + pad, b.bottom + pad)
        stroke.color = MayaOverlay.SAFFRON
        stroke.alpha = 255
        stroke.strokeWidth = 4 * density
        canvas.drawRoundRect(box, 18 * density, 18 * density, stroke)
        val grow = t * 14 * density
        stroke.alpha = ((1 - t) * 160).toInt()
        stroke.strokeWidth = 3 * density
        canvas.drawRoundRect(box.left - grow, box.top - grow, box.right + grow, box.bottom + grow, 22 * density, 22 * density, stroke)

        // Arrow above the element pointing down, or below pointing up when the element is near the top.
        val cx = b.centerX.toFloat()
        val down = b.top > 140 * density
        val bob = sin(2 * PI * t).toFloat() * 8 * density
        val gap = 14 * density
        val tipY = if (down) box.top - gap + bob else box.bottom + gap + bob
        val dir = if (down) -1 else 1 // from the tip towards the tail
        val head = 26 * density
        val headW = 22 * density
        val shaftW = 9 * density
        val shaftLen = 34 * density
        arrow.reset()
        arrow.moveTo(cx, tipY)
        arrow.lineTo(cx - headW, tipY + dir * head)
        arrow.lineTo(cx - shaftW / 2, tipY + dir * head)
        arrow.lineTo(cx - shaftW / 2, tipY + dir * (head + shaftLen))
        arrow.lineTo(cx + shaftW / 2, tipY + dir * (head + shaftLen))
        arrow.lineTo(cx + shaftW / 2, tipY + dir * head)
        arrow.lineTo(cx + headW, tipY + dir * head)
        arrow.close()
        fill.shader = LinearGradient(cx, tipY, cx, tipY + dir * (head + shaftLen), MayaOverlay.SAFFRON, MayaOverlay.LOTUS, Shader.TileMode.CLAMP)
        canvas.drawPath(arrow, fill)
        fill.shader = null
        stroke.color = MayaOverlay.INK
        stroke.alpha = 255
        stroke.strokeWidth = 2 * density
        canvas.drawPath(arrow, stroke)
    }

    /** Ghost finger: a fingertip dot that presses in, with a ring spreading out. */
    private fun drawRipple(canvas: Canvas, r: Ripple, now: Long) {
        val t = (now - r.start) / RIPPLE_MS.toFloat()
        val dot = (22 - 6 * t) * density
        fill.color = MayaOverlay.SAFFRON
        fill.alpha = ((1 - t) * 170).toInt()
        canvas.drawCircle(r.x, r.y, dot, fill)
        stroke.color = Color.WHITE
        stroke.alpha = ((1 - t) * 255).toInt()
        stroke.strokeWidth = 3 * density
        canvas.drawCircle(r.x, r.y, dot, stroke)
        stroke.color = MayaOverlay.SAFFRON
        stroke.alpha = ((1 - t) * 200).toInt()
        canvas.drawCircle(r.x, r.y, dot + t * 40 * density, stroke)
    }

    private companion object {
        const val RIPPLE_MS = 750L
        const val GLOW_LAYERS = 6
    }
}

/** The floating lotus: a glass orb in the state colour with a mic; tap to talk to Maya. */
@SuppressLint("ViewConstructor")
private class Bubble(context: Context, private val onTap: () -> Unit) : View(context) {

    var phase: VoicePhase = VoicePhase.READY
    /** Finger on it: drawn a little smaller, like a pressed button. */
    var held = false

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    init {
        contentDescription = "माया से बात करें · Talk to Maya"
        isClickable = true
        setOnClickListener { onTap() }
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDraw(canvas: Canvas) {
        val c = width / 2f
        val r = (c - 3 * density) * (if (held) 0.9f else 1f)
        val colour = when (phase) {
            VoicePhase.LISTENING -> MayaOverlay.LOTUS
            VoicePhase.THINKING -> MayaOverlay.VIOLET
            else -> MayaOverlay.SAFFRON
        }
        paint.style = Paint.Style.FILL
        paint.shader = android.graphics.RadialGradient(c * 0.8f, c * 0.7f, r, MayaOverlay.SAFFRON_TINT, colour, Shader.TileMode.CLAMP)
        canvas.drawCircle(c, c, r, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f * density
        paint.color = MayaOverlay.INK
        canvas.drawCircle(c, c, r, paint)
        val w = width.toFloat()
        paint.color = MayaOverlay.INK
        paint.style = Paint.Style.FILL
        box.set(w * 0.42f, w * 0.26f, w * 0.58f, w * 0.54f)
        canvas.drawRoundRect(box, w * 0.08f, w * 0.08f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = w * 0.045f
        paint.strokeCap = Paint.Cap.ROUND
        box.set(w * 0.34f, w * 0.38f, w * 0.66f, w * 0.64f)
        canvas.drawArc(box, 0f, 180f, false, paint)
        canvas.drawLine(w * 0.5f, w * 0.64f, w * 0.5f, w * 0.74f, paint)
    }
}

/**
 * HoldToConfirm: press and hold for [HOLD_MS] while the fill grows; letting go early does nothing.
 * One haptic tick when it completes. Screen-reader users confirm with the long-press action.
 */
@SuppressLint("ViewConstructor")
private class HoldButton(
    context: Context,
    private val label: String,
    private val spoken: String,
    private val onConfirm: () -> Unit,
) : View(context) {

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 19 * resources.displayMetrics.scaledDensity
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val box = RectF()
    private var progress = 0f
    private var done = false
    private var animator: ValueAnimator? = null
    private val hold = HoldTimer(HOLD_MS.toLong())
    /** Confirms when the hold has really lasted [HOLD_MS], by the clock: the fill animation only shows it. */
    private val holdCheck = Runnable { if (hold.done(SystemClock.uptimeMillis())) complete() }

    init {
        contentDescription = "$label · $spoken"
        isLongClickable = true
        // Only screen readers reach this: onTouchEvent below never starts the normal long-press timer.
        setOnLongClickListener { complete(); true }
    }

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        paint.color = MayaOverlay.LEAF
        paint.alpha = 90
        canvas.drawRoundRect(box, r, r, paint)
        paint.alpha = 255
        box.set(0f, 0f, width * progress.coerceAtLeast(0.001f), height.toFloat())
        canvas.drawRoundRect(box, r, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * density
        paint.color = MayaOverlay.LEAF
        box.set(density, density, width - density, height - density)
        canvas.drawRoundRect(box, r, r, paint)
        paint.style = Paint.Style.FILL
        textPaint.color = if (progress > 0.5f) Color.WHITE else MayaOverlay.INK
        canvas.drawText(label, width / 2f, height / 2f - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (done) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                hold.down(SystemClock.uptimeMillis())
                removeCallbacks(holdCheck)
                postDelayed(holdCheck, HOLD_MS.toLong())
                // With animations turned off this jumps to full at once; the hold still takes HOLD_MS.
                animateTo(1f, HOLD_MS.toLong(), null)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                hold.up()
                removeCallbacks(holdCheck)
                animateTo(0f, 200L, null)
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(holdCheck)
        super.onDetachedFromWindow()
    }

    private fun animateTo(target: Float, ms: Long, end: (() -> Unit)?) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(progress, target).setDuration(ms).apply {
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            if (end != null) {
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(animation: android.animation.Animator) { if (!cancelled) end() }
                })
            }
            start()
        }
    }

    private fun complete() {
        if (done) return
        done = true
        progress = 1f
        invalidate()
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        onConfirm()
    }

    private companion object {
        const val HOLD_MS = 1_200f
    }
}
