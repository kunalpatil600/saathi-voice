package com.saathi.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.saathi.app.ui.theme.LocalSaathiColors
import com.saathi.app.ui.theme.SaathiSize
import com.saathi.app.ui.theme.SaathiType

private val LIFT = 6.dp
private val PRESS_DROP = 4.dp

/**
 * The Saathi primary action: an 80dp pill, saffron → saffron-deep, saffron-ink outline and a solid
 * lavender "step" underneath that collapses when pressed (reads as pressable in bright sunlight).
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
) {
    val colors = LocalSaathiColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(percent = 50)

    Box(modifier.fillMaxWidth().height(SaathiSize.primaryAction + LIFT)) {
        Box(
            Modifier.fillMaxWidth().height(SaathiSize.primaryAction).offset(y = LIFT)
                .background(colors.lift, shape),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(SaathiSize.primaryAction)
                .offset(y = if (pressed || loading) PRESS_DROP else 0.dp)
                .background(Brush.verticalGradient(listOf(colors.saffron, colors.saffronDeep)), shape)
                .border(2.dp, colors.saffronInk, shape)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = !loading,
                    role = Role.Button,
                    onClick = onClick,
                ),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    color = colors.onSaffron,
                    strokeWidth = 3.dp,
                )
                Box(Modifier.size(12.dp))
            }
            Text(text, style = SaathiType.label, color = colors.onSaffron)
        }
    }
}

/** A message in the user's script with an optional English echo underneath. */
@Composable
fun BilingualText(
    native: String,
    echo: String?,
    modifier: Modifier = Modifier,
) {
    val colors = LocalSaathiColors.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(native, style = SaathiType.body, color = colors.ink)
        if (echo != null) Text(echo, style = SaathiType.helper, color = colors.inkMuted)
    }
}

/** Soft clay card for problems. Never alarm red; announced by screen readers when it appears. */
@Composable
fun ProblemCard(native: String, echo: String, modifier: Modifier = Modifier) {
    val colors = LocalSaathiColors.current
    BilingualText(
        native = native,
        echo = echo,
        modifier = modifier
            .fillMaxWidth()
            .background(colors.clayTint, RoundedCornerShape(SaathiSize.radiusMd))
            .border(2.dp, colors.clay, RoundedCornerShape(SaathiSize.radiusMd))
            .padding(16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
