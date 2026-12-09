package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.model.AssistantState
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.IndigoTertiary
import com.example.ui.theme.TealSecondary
import kotlin.math.abs

/**
 * Emblema visual leve do Jarvis sem animações contínuas.
 * Apenas realiza transição breve de cor quando o estado do assistente muda,
 * mantendo consumo mínimo de CPU/GPU na Echo Show 5 Gen 2.
 */
@Composable
fun JarvisOrbVisualizer(
    state: AssistantState,
    micLevel: Float,
    stateLabel: String,
    modifier: Modifier = Modifier,
    orbSize: Dp = 156.dp
) {
    val isActiveConversation = state in setOf(
        AssistantState.WAKE_WORD_DETECTED,
        AssistantState.CONNECTING_GEMINI,
        AssistantState.LISTENING,
        AssistantState.PROCESSING,
        AssistantState.RESPONDING
    )

    val targetColor = when (state) {
        AssistantState.INITIALIZING -> MaterialTheme.colorScheme.onSurfaceVariant
        AssistantState.AWAITING_WAKE_WORD -> CyanPrimary
        AssistantState.WAKE_WORD_DETECTED -> TealSecondary
        AssistantState.CONNECTING_GEMINI -> IndigoTertiary
        AssistantState.LISTENING -> CyanPrimary
        AssistantState.PROCESSING -> AmberWarning
        AssistantState.RESPONDING -> TealSecondary
        AssistantState.DISCONNECTED -> MaterialTheme.colorScheme.outline
        AssistantState.MICROPHONE_ERROR,
        AssistantState.INTERNET_ERROR -> CoralError
    }

    val coreColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(durationMillis = 200),
        label = "orb_color"
    )

    val surfaceColor = MaterialTheme.colorScheme.surface
    val boundedMic = micLevel.coerceIn(0f, 1f)

    Box(
        modifier = modifier
            .size(orbSize)
            .semantics { contentDescription = stateLabel },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val minDim = size.minDimension
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = minDim * 0.34f
            val outerRingRadius = minDim * 0.45f

            // Halo estático suave para profundidade sem loop de renderização
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = if (isActiveConversation) 0.28f else 0.14f),
                        coreColor.copy(alpha = 0.04f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = minDim * 0.50f
                ),
                radius = minDim * 0.50f,
                center = center
            )

            // Anel externo discreto
            drawCircle(
                color = coreColor.copy(alpha = if (isActiveConversation) 0.42f else 0.22f),
                radius = outerRingRadius,
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
            )

            // Núcleo sólido minimalista com borda iluminada
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = 0.24f),
                        surfaceColor.copy(alpha = 0.96f)
                    ),
                    center = center,
                    radius = baseRadius
                ),
                radius = baseRadius,
                center = center
            )
            drawCircle(
                color = coreColor,
                radius = baseRadius,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )

            // Barras acústicas limpas e proporcionais ao estado (sem animação constante)
            val barCount = 5
            val barSpacing = 7.dp.toPx()
            val totalWidth = (barCount - 1) * barSpacing
            val startX = center.x - totalWidth / 2f

            for (i in 0 until barCount) {
                val distFromMid = abs(i - 2)
                val baseBar = 1f - distFromMid * 0.22f
                val levelScale = when (state) {
                    AssistantState.RESPONDING -> 0.85f * baseBar
                    AssistantState.LISTENING -> (0.35f + boundedMic * 0.65f) * baseBar
                    AssistantState.WAKE_WORD_DETECTED,
                    AssistantState.CONNECTING_GEMINI,
                    AssistantState.PROCESSING -> 0.60f * baseBar
                    AssistantState.AWAITING_WAKE_WORD -> 0.30f * baseBar
                    else -> 0.18f * baseBar
                }
                val halfHeight = (baseRadius * 0.46f) * levelScale.coerceIn(0.14f, 1f)
                val x = startX + i * barSpacing
                drawLine(
                    color = coreColor,
                    start = Offset(x, center.y - halfHeight),
                    end = Offset(x, center.y + halfHeight),
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
