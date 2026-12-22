package io.github.asm0dey.ankim.ui.theme

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val CORNER = 20.dp
private val DEPTH = 5.dp

/** A thick, toy-like slab: [face] with a lower [edge] that is [depth] high, and an optional [shine] along the top. */
fun Modifier.clay(
    face: Color,
    edge: Color,
    corner: Dp = CORNER,
    depth: Dp = DEPTH,
    shine: Color = Color.Transparent,
): Modifier =
    padding(bottom = depth).drawBehind {
        val radius = CornerRadius(corner.toPx())
        drawRoundRect(edge, topLeft = Offset(0f, depth.toPx()), size = size, cornerRadius = radius)
        drawRoundRect(face, cornerRadius = radius)
        drawRoundRect(Brush.verticalGradient(listOf(shine, shine.copy(alpha = 0f)), endY = 8.dp.toPx()), cornerRadius = radius)
    }

/** The app's button. The one main action of a screen is [primary]. [textColor] is for the values of a choice field. */
@Composable
fun ClayButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    textColor: Color = Color.Unspecified,
) {
    val scheme = MaterialTheme.colorScheme
    val colors = AnkimTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    // Pressing pushes the face down onto its edge, so the button keeps its height.
    val sunk by animateDpAsState(if (pressed) 4.dp else 0.dp, tween(100), label = "sunk")
    Box(
        modifier
            .then(if (focused) Modifier.border(3.dp, scheme.onBackground, RoundedCornerShape(CORNER)) else Modifier)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(top = sunk)
            .clay(
                face = if (primary) scheme.primary else scheme.surface,
                edge = if (primary) colors.primaryEdge else colors.edge,
                depth = DEPTH - sunk,
                shine = if (primary) Color.White.copy(alpha = 0.35f) else Color.Transparent,
            ).defaultMinSize(minHeight = 52.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = textColor.takeOrElse { if (primary) scheme.onPrimary else scheme.onSurface },
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
        )
    }
}
