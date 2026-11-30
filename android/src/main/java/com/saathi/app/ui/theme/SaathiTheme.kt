package com.saathi.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Saathi design tokens (Sunlight theme).
 */

@Immutable
data class SaathiColors(
    val ground: Color,
    val surface: Color,
    val surfaceSunk: Color,
    val ink: Color,
    val inkMuted: Color,
    val line: Color,
    val saffron: Color,
    val onSaffron: Color,
    val saffronInk: Color,
    val saffronTint: Color,
    val saffronDeep: Color,
    val lotusTint: Color,
    val violetTint: Color,
    val clay: Color,
    val clayTint: Color,
    /** The solid 6dp "step" under big buttons (`lift` shadow token). */
    val lift: Color,
)

val SunlightColors = SaathiColors(
    ground = Color(0xFFFFF8EE),
    surface = Color(0xFFFFFFFF),
    surfaceSunk = Color(0xFFF1EAFB),
    ink = Color(0xFF22163A),
    inkMuted = Color(0xFF5B4B73),
    line = Color(0xFF8A7CA3),
    saffron = Color(0xFFFF9933),
    onSaffron = Color(0xFF22163A),
    saffronInk = Color(0xFFA34D00),
    saffronTint = Color(0xFFFFE2C2),
    saffronDeep = Color(0xFFF2731D),
    lotusTint = Color(0xFFFADCE8),
    violetTint = Color(0xFFE4DBF7),
    clay = Color(0xFFB4472A),
    clayTint = Color(0xFFFBDBD0),
    lift = Color(0xFFDCCFEF),
)

/** Type scale from the design system. Body text is never below 20sp; [helper] is only for echoes. */
object SaathiType {
    val title = TextStyle(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold)
    val greeting = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
    val body = TextStyle(fontSize = 20.sp, lineHeight = 30.sp, fontWeight = FontWeight.Medium)
    val label = TextStyle(fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
    val helper = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
}

object SaathiSize {
    val tapMin = 64.dp
    val primaryAction = 80.dp
    val sideMargin = 24.dp
    val radiusMd = 20.dp
}

val LocalSaathiColors = staticCompositionLocalOf { SunlightColors }

@Composable
fun SaathiTheme(content: @Composable () -> Unit) {
    val colors = SunlightColors
    val scheme = lightColorScheme(
        primary = colors.saffron,
        onPrimary = colors.onSaffron,
        background = colors.ground,
        onBackground = colors.ink,
        surface = colors.surface,
        onSurface = colors.ink,
        onSurfaceVariant = colors.inkMuted,
        outline = colors.line,
        error = colors.clay,
    )
    CompositionLocalProvider(LocalSaathiColors provides colors) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
