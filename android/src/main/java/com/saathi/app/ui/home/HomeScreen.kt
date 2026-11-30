package com.saathi.app.ui.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saathi.app.auth.AuthSession
import com.saathi.app.device.MayaAccessibilityService
import com.saathi.app.ui.components.BilingualText
import com.saathi.app.ui.components.PrimaryButton
import com.saathi.app.ui.components.ProblemCard
import com.saathi.app.ui.theme.LocalSaathiColors
import com.saathi.app.ui.theme.SaathiSize
import com.saathi.app.ui.theme.SaathiTheme
import com.saathi.app.ui.theme.SaathiType
import com.saathi.app.voice.ConfirmUi
import com.saathi.app.voice.VoicePhase
import com.saathi.app.voice.VoiceProblem
import com.saathi.app.voice.VoiceUiState

/** Home: Maya's talk button, the wake word, and what she heard. Handles the microphone permission. */
@Composable
fun HomeRoute(session: AuthSession, viewModel: HomeViewModel, onLogout: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    fun hasMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    var micAllowed by remember { mutableStateOf(hasMic()) }
    var blocked by remember { mutableStateOf(false) } // "don't ask again": only Settings can grant it now
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micAllowed = granted
        blocked = !granted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false
    }
    var screenAccess by remember { mutableStateOf(MayaAccessibilityService.isEnabled(context)) }
    // The user may grant these in Settings and come back.
    LifecycleResumeEffect(Unit) {
        micAllowed = hasMic()
        screenAccess = MayaAccessibilityService.isEnabled(context)
        onPauseOrDispose { }
    }
    // Listen only while the screen is visible and the mic is allowed.
    LifecycleStartEffect(micAllowed) {
        if (micAllowed) viewModel.onVisible()
        onStopOrDispose { viewModel.onHidden() }
    }

    val state by viewModel.state.collectAsStateWithLifecycle()

    // Calls and WhatsApp messages need the contacts list; ask only when Maya first needs it.
    val askContacts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        viewModel.onContactsPermission(granted)
    }
    LaunchedEffect(state.needsContactsPermission) {
        if (state.needsContactsPermission) askContacts.launch(Manifest.permission.READ_CONTACTS)
    }

    // The "Maya is listening" notification of the background service; asked once, after the mic.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(micAllowed) {
        if (micAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    HomeScreen(
        session = session,
        state = state,
        micAllowed = micAllowed,
        micBlocked = blocked,
        onAllowMic = {
            if (blocked) {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                )
            } else {
                askMic.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onTalk = viewModel::onTalk,
        onConfirm = viewModel::onConfirm,
        onStopTask = viewModel::onStopTask,
        onLogout = onLogout,
        screenAccessOn = screenAccess,
        onOpenAccessibilitySettings = {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        },
        onOpenAppInfo = {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
            )
        },
    )
}

@Composable
fun HomeScreen(
    session: AuthSession,
    state: VoiceUiState,
    micAllowed: Boolean,
    micBlocked: Boolean,
    onAllowMic: () -> Unit,
    onTalk: () -> Unit,
    onLogout: () -> Unit,
    onConfirm: (Boolean) -> Unit = {},
    onStopTask: () -> Unit = {},
    screenAccessOn: Boolean = true,
    onOpenAccessibilitySettings: () -> Unit = {},
    onOpenAppInfo: () -> Unit = {},
) {
    val colors = LocalSaathiColors.current
    val greeting = session.displayName?.let { "नमस्ते, $it जी" } ?: "नमस्ते!"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.saffronTint, colors.ground, colors.lotusTint)))
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = SaathiSize.sideMargin, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Text(greeting, style = SaathiType.greeting, color = colors.saffronInk, textAlign = TextAlign.Center)

        if (!micAllowed) {
            MicPermissionCard(blocked = micBlocked, onAllow = onAllowMic)
        } else {
            Spacer(Modifier.size(8.dp))
            TalkOrb(phase = state.phase, onClick = onTalk)
            StatusLine(state)
            state.confirm?.let { ConfirmCard(it, onConfirm) }
            state.task?.let { TaskCard(it.title, onStopTask) }
            state.problem?.let { ProblemCard(native = it.hindi, echo = it.english) }
            state.heard?.let { HeardCard(it) }
            state.reply?.let { ReplyCard(it) }
            if (!screenAccessOn) ScreenAccessCard(onOpenAccessibilitySettings, onOpenAppInfo)
        }

        Spacer(Modifier.size(8.dp))
        OutlinedButton(
            onClick = onLogout,
            modifier = Modifier.fillMaxWidth().heightIn(min = SaathiSize.tapMin),
            shape = RoundedCornerShape(percent = 50),
            border = BorderStroke(2.dp, colors.line),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.ink),
        ) {
            Text("लॉग-आउट करें · Log out", style = SaathiType.label)
        }
    }
}

@Composable
private fun MicPermissionCard(blocked: Boolean, onAllow: () -> Unit) {
    val colors = LocalSaathiColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RoundedCornerShape(SaathiSize.radiusMd))
            .border(2.dp, colors.line, RoundedCornerShape(SaathiSize.radiusMd))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BilingualText(
            native = "आपकी बात सुनने के लिए मुझे माइक चाहिए। मैं तभी सुनती हूँ जब साथी खुला हो।",
            echo = "I need the microphone to hear you. I only listen while Saathi is open.",
        )
        if (blocked) {
            BilingualText(
                native = "सेटिंग्स में \"अनुमतियाँ\" → \"माइक्रोफ़ोन\" → \"अनुमति दें\" चुनिए।",
                echo = "In Settings, choose Permissions → Microphone → Allow.",
            )
        }
        PrimaryButton(
            text = if (blocked) "सेटिंग्स खोलें · Open settings" else "माइक चालू करें · Allow mic",
            onClick = onAllow,
        )
    }
}

/** Asks the user to turn on Maya's screen access (the accessibility service), with the restricted-settings tip. */
@Composable
private fun ScreenAccessCard(onOpenSettings: () -> Unit, onOpenAppInfo: () -> Unit) {
    val colors = LocalSaathiColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RoundedCornerShape(SaathiSize.radiusMd))
            .border(2.dp, colors.line, RoundedCornerShape(SaathiSize.radiusMd))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        BilingualText(
            native = "ऐप में बटन दबाने और लिखने के लिए माया को एक अनुमति चाहिए।",
            echo = "To tap and type in apps for you, Maya needs one setting turned on.",
        )
        BilingualText(
            native = "सेटिंग्स → सुलभता (Accessibility) → Saathi → चालू करें",
            echo = "Settings → Accessibility → Saathi → turn on",
        )
        PrimaryButton(text = "सेटिंग खोलें · Open settings", onClick = onOpenSettings)
        BilingualText(
            native = "अगर Saathi धुंधला दिखे: ऐप जानकारी → ⋮ → \"प्रतिबंधित सेटिंग की अनुमति दें\"",
            echo = "If Saathi is greyed out: App info → ⋮ → \"Allow restricted settings\"",
        )
        OutlinedButton(
            onClick = onOpenAppInfo,
            modifier = Modifier.fillMaxWidth().heightIn(min = SaathiSize.tapMin),
            shape = RoundedCornerShape(percent = 50),
            border = BorderStroke(2.dp, colors.line),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.ink),
        ) {
            Text("ऐप जानकारी · App info", style = SaathiType.label)
        }
    }
}

/** Maya asks before a send/call/delete… tap. Shown here when Saathi is in front; elsewhere the overlay shows it. */
@Composable
private fun ConfirmCard(confirm: ConfirmUi, onAnswer: (Boolean) -> Unit) {
    val colors = LocalSaathiColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.saffronTint, RoundedCornerShape(SaathiSize.radiusMd))
            .border(2.dp, colors.saffron, RoundedCornerShape(SaathiSize.radiusMd))
            .padding(20.dp)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        BilingualText(native = confirm.main, echo = confirm.echo)
        PrimaryButton(text = "हाँ · Yes", onClick = { onAnswer(true) })
        OutlinedButton(
            onClick = { onAnswer(false) },
            modifier = Modifier.fillMaxWidth().heightIn(min = SaathiSize.tapMin),
            shape = RoundedCornerShape(percent = 50),
            border = BorderStroke(2.dp, colors.line),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.ink),
        ) {
            Text("नहीं · No", style = SaathiType.label)
        }
    }
}

/** A task is running: its title and the Stop button (safety rule 4). */
@Composable
private fun TaskCard(title: String, onStop: () -> Unit) {
    val colors = LocalSaathiColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RoundedCornerShape(SaathiSize.radiusMd))
            .border(2.dp, colors.line, RoundedCornerShape(SaathiSize.radiusMd))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("माया कर रही है · Maya is doing", style = SaathiType.helper, color = colors.inkMuted)
        Text(title, style = SaathiType.title, color = colors.ink)
        OutlinedButton(
            onClick = onStop,
            modifier = Modifier.fillMaxWidth().heightIn(min = SaathiSize.tapMin),
            shape = RoundedCornerShape(percent = 50),
            border = BorderStroke(2.dp, colors.clay),
            colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.clayTint, contentColor = colors.ink),
        ) {
            Text("रोकें · Stop", style = SaathiType.label)
        }
    }
}

/** The big round talk button. Saffron when ready, pulsing while listening, lavender while thinking. */
@Composable
private fun TalkOrb(phase: VoicePhase, onClick: () -> Unit) {
    val colors = LocalSaathiColors.current
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 1f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "pulseScale",
    )
    val fill = when (phase) {
        VoicePhase.LISTENING -> Brush.verticalGradient(listOf(colors.saffronDeep, colors.saffronInk))
        VoicePhase.THINKING -> Brush.verticalGradient(listOf(colors.violetTint, colors.lift))
        VoicePhase.OFF -> Brush.verticalGradient(listOf(colors.surfaceSunk, colors.line))
        VoicePhase.READY -> Brush.verticalGradient(listOf(colors.saffron, colors.saffronDeep))
    }
    val description = when (phase) {
        VoicePhase.LISTENING -> "बोल लिया, रोकें · Done speaking"
        else -> "माया से बात करें · Talk to Maya"
    }
    Box(
        modifier = Modifier
            .size(ORB_SIZE)
            .scale(if (phase == VoicePhase.LISTENING) pulse else 1f)
            .background(fill, CircleShape)
            .border(3.dp, colors.saffronInk, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (phase == VoicePhase.THINKING) {
            CircularProgressIndicator(Modifier.size(72.dp), color = colors.saffronInk, strokeWidth = 6.dp)
        } else {
            MicGlyph(color = if (phase == VoicePhase.OFF) colors.inkMuted else colors.onSaffron)
        }
    }
}

/** A simple microphone drawn in place (no icon library). */
@Composable
private fun MicGlyph(color: Color) {
    Canvas(Modifier.size(84.dp)) {
        val w = size.width
        val stroke = w * 0.07f
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.35f, w * 0.05f),
            size = Size(w * 0.30f, w * 0.52f),
            cornerRadius = CornerRadius(w * 0.15f),
        )
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.22f, w * 0.22f),
            size = Size(w * 0.56f, w * 0.52f),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        drawLine(color, Offset(w * 0.5f, w * 0.74f), Offset(w * 0.5f, w * 0.90f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.36f, w * 0.92f), Offset(w * 0.64f, w * 0.92f), stroke, StrokeCap.Round)
    }
}

@Composable
private fun StatusLine(state: VoiceUiState) {
    val (native, echo) = when (state.phase) {
        VoicePhase.READY -> if (state.wakeWordReady) {
            "\"हे माया\" बोलिए या बटन दबाइए" to "Say \"Hey Maya\" or tap the button"
        } else {
            "बोलने के लिए बटन दबाइए" to "Tap the button to speak"
        }
        VoicePhase.LISTENING -> "सुन रही हूँ… बोलिए। बोल लिया तो बटन फिर दबाइए।" to "Listening… speak now. Tap again when done."
        VoicePhase.THINKING -> "समझ रही हूँ…" to "Understanding…"
        VoicePhase.OFF -> "माइक बंद है। बटन दबाइए।" to "Microphone is off. Tap the button."
    }
    Column(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(native, style = SaathiType.body, color = LocalSaathiColors.current.ink, textAlign = TextAlign.Center)
        Text(echo, style = SaathiType.helper, color = LocalSaathiColors.current.inkMuted, textAlign = TextAlign.Center)
    }
}

@Composable
private fun HeardCard(text: String) {
    val colors = LocalSaathiColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface, RoundedCornerShape(SaathiSize.radiusMd))
            .border(2.dp, colors.line, RoundedCornerShape(SaathiSize.radiusMd))
            .padding(20.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("आपने कहा · You said", style = SaathiType.helper, color = colors.inkMuted)
        Text(text, style = SaathiType.title, color = colors.ink)
    }
}

/** Maya's answer, in her colours (saffron tint, saffron-ink label). */
@Composable
private fun ReplyCard(text: String) {
    val colors = LocalSaathiColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.saffronTint, RoundedCornerShape(SaathiSize.radiusMd))
            .border(2.dp, colors.saffron, RoundedCornerShape(SaathiSize.radiusMd))
            .padding(20.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("माया · Maya", style = SaathiType.helper, color = colors.saffronInk)
        Text(text, style = SaathiType.body, color = colors.ink)
    }
}

private val ORB_SIZE = 200.dp

@Preview(showBackground = true, heightDp = 800)
@Composable
private fun HomeScreenPreview() {
    SaathiTheme {
        HomeScreen(
            session = AuthSession("a", 0, "r", 0, "id", "kamla@example.com", "Kamla"),
            state = VoiceUiState(
                phase = VoicePhase.READY,
                wakeWordReady = true,
                heard = "व्हाट्सऐप खोलो",
                reply = "ठीक है, व्हाट्सऐप खोल रही हूँ।",
                problem = VoiceProblem.NO_INTERNET,
            ),
            micAllowed = true,
            micBlocked = false,
            onAllowMic = {},
            onTalk = {},
            onLogout = {},
        )
    }
}
