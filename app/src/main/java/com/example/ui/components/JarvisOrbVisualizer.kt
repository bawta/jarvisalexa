package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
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
import androidx.compose.ui.geometry.Size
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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Núcleo visual futurista central do Jarvis.
 * Por eficiência energética na Echo Show 5 Gen 2, a rotação contínua só executa nos
 * estados ativos de conversa; em espera ("Aguardando palavra Jarvis"), mantém desenho estático leve.
 */
@Composable
fun JarvisOrbVisualizer(
    state: AssistantState,
    micLevel: Float,
    stateLabel: String,
    modifier: Modifier = Modifier,
    orbSize: Dp = 196.dp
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
        animationSpec = spring(stiffness = Spring.StiffnessLow),
        label = "orb_color"
    )

    val smoothedMic by animateFloatAsState(
        targetValue = micLevel.coerceIn(0f, 1f),
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "mic_rms"
    )

    // Só cria loop de animação quando em conversa ativa para poupar CPU/GPU em standby.
    val activePhase = if (isActiveConversation) {
        val transition = rememberInfiniteTransition(label = "jarvis_active_phase")
        val phase by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "sweep_angle"
        )
        phase
    } else {
        0f
    }

    val surfaceColor = MaterialTheme.colorScheme.surface

    Box(
        modifier = modifier
            .size(orbSize)
            .semantics { contentDescription = stateLabel },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val minDim = size.minDimension
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = minDim * 0.31f
            val pulseBoost = when (state) {
                AssistantState.WAKE_WORD_DETECTED -> minDim * 0.06f
                AssistantState.LISTENING -> smoothedMic * (minDim * 0.08f)
                AssistantState.RESPONDING -> minDim * 0.05f * abs(sin(activePhase * PI / 180.0)).toFloat()
                else -> smoothedMic * (minDim * 0.03f)
            }

            // Halo externo suave
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = if (isActiveConversation) 0.34f else 0.16f),
                        coreColor.copy(alpha = 0.04f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = minDim * 0.50f
                ),
                radius = minDim * 0.50f,
                center = center
            )

            // Anel orbital externo
            val outerRingRadius = minDim * 0.43f
            drawCircle(
                color = coreColor.copy(alpha = 0.22f),
                radius = outerRingRadius,
                center = center,
                style = Stroke(width = 1.5.dp.toPx())
            )

            if (isActiveConversation) {
                drawArc(
                    color = coreColor.copy(alpha = 0.85f),
                    startAngle = activePhase,
                    sweepAngle = 82f,
                    useCenter = false,
                    topLeft = Offset(center.x - outerRingRadius, center.y - outerRingRadius),
                    size = Size(outerRingRadius * 2f, outerRingRadius * 2f),
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                )
                drawArc(
                    color = coreColor.copy(alpha = 0.45f),
                    startAngle = activePhase + 180f,
                    sweepAngle = 54f,
                    useCenter = false,
                    topLeft = Offset(center.x - outerRingRadius, center.y - outerRingRadius),
                    size = Size(outerRingRadius * 2f, outerRingRadius * 2f),
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Anel intermediário responsivo ao áudio
            val midRadius = baseRadius + pulseBoost + 8.dp.toPx()
            drawCircle(
                color = coreColor.copy(alpha = 0.48f),
                radius = midRadius,
                center = center,
                style = Stroke(width = 2.dp.toPx())
            )

            // Núcleo escuro com borda luminosa
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = 0.28f),
                        surfaceColor.copy(alpha = 0.94f)
                    ),
                    center = center,
                    radius = baseRadius + pulseBoost
                ),
                radius = baseRadius + pulseBoost,
                center = center
            )
            drawCircle(
                color = coreColor,
                radius = baseRadius + pulseBoost,
                center = center,
                style = Stroke(width = 2.2.dp.toPx())
            )

            // Barras centrais minimalistas de onda acústica
            val barCount = 5
            val barSpacing = 8.dp.toPx()
            val totalWidth = (barCount - 1) * barSpacing
            val startX = center.x - totalWidth / 2f

            for (i in 0 until barCount) {
                val distFromMid = abs(i - 2)
                val baseBar = (1f - distFromMid * 0.22f)
                val dynamicScale = when (state) {
                    AssistantState.RESPONDING ->
                        0.45f + 0.55f * abs(sin((activePhase + i * 45f) * PI / 180.0)).toFloat()
                    AssistantState.PROCESSING,
                    AssistantState.CONNECTING_GEMINI ->
                        0.35f + 0.45f * abs(sin((activePhase * 1.4f + i * 60f) * PI / 180.0)).toFloat()
                    AssistantState.LISTENING ->
                        (0.28f + smoothedMic * 0.85f * baseBar).coerceIn(0.22f, 1.0f)
                    AssistantState.AWAITING_WAKE_WORD ->
                        (0.20f + smoothedMic * 0.55f * baseBar).coerceIn(0.18f, 0.85f)
                    AssistantState.WAKE_WORD_DETECTED -> 0.95f * baseBar
                    else -> 0.16f * baseBar
                }
                val halfHeight = (baseRadius * 0.46f) * dynamicScale
                val x = startX + i * barSpacing
                drawLine(
                    color = coreColor,
                    start = Offset(x, center.y - halfHeight),
                    end = Offset(x, center.y + halfHeight),
                    strokeWidth = 3.2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
