package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AssistantState
import com.example.model.AssistantUiSnapshot
import com.example.model.GeminiConnectionState
import com.example.model.MicOwner
import com.example.model.PendingCommandConfirmation
import com.example.ui.components.JarvisOrbVisualizer
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.CoralError
import com.example.ui.theme.CyanPrimary
import com.example.ui.theme.IndigoTertiary
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.TealSecondary

/**
 * Painel principal do Jarvis com design limpo, profissional e leve.
 * Sem animações constantes e sem manter a tela ativa desnecessariamente.
 */
@Composable
fun JarvisDashboardScreen(
    snapshot: AssistantUiSnapshot,
    enableAudioPlayback: Boolean,
    playbackVolume: Float,
    onRequestMicPermission: () -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onStartConversation: () -> Unit,
    onEndConversation: () -> Unit,
    onInterruptResponse: () -> Unit,
    onConfirmPendingCommand: () -> Unit,
    onCancelPendingCommand: () -> Unit,
    onTogglePlayback: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onSendTextCommand: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val stateLabel = stateLabelFor(snapshot.state)

    Scaffold(
        containerColor = ObsidianBg,
        contentWindowInsets = WindowInsets.safeDrawing
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            ObsidianBg,
                            ObsidianSurface.copy(alpha = 0.85f),
                            ObsidianBg
                        )
                    )
                )
                .padding(innerPadding)
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                val isWideLandscape = maxWidth >= 680.dp && maxWidth > maxHeight

                if (isWideLandscape) {
                    // Layout compacto horizontal ideal para Echo Show 5 Gen 2 e tablets
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            TopHeaderBar(onOpenSettings = onOpenSettings)

                            AssistantStateStage(
                                snapshot = snapshot,
                                stateLabel = stateLabel,
                                orbSize = 148.dp
                            )

                            StatusIndicatorsRow(snapshot = snapshot)
                        }

                        Column(
                            modifier = Modifier
                                .weight(1.05f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            VoiceActivityIndicators(snapshot = snapshot)

                            snapshot.pendingConfirmation?.let { pending ->
                                PendingConfirmationCard(
                                    confirmation = pending,
                                    onConfirm = onConfirmPendingCommand,
                                    onCancel = onCancelPendingCommand
                                )
                            }

                            ControlDeck(
                                snapshot = snapshot,
                                enableAudioPlayback = enableAudioPlayback,
                                playbackVolume = playbackVolume,
                                onRequestMicPermission = onRequestMicPermission,
                                onStartService = onStartService,
                                onStopService = onStopService,
                                onStartConversation = onStartConversation,
                                onEndConversation = onEndConversation,
                                onInterruptResponse = onInterruptResponse,
                                onTogglePlayback = onTogglePlayback,
                                onVolumeChange = onVolumeChange
                            )

                            ConversationPreviewCard(
                                snapshot = snapshot,
                                onSendTextCommand = onSendTextCommand
                            )
                        }
                    }
                } else {
                    // Layout vertical limpo para smartphones e telas menores
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 560.dp)
                            .align(Alignment.Center)
                            .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        TopHeaderBar(onOpenSettings = onOpenSettings)

                        StatusIndicatorsRow(snapshot = snapshot)

                        AssistantStateStage(
                            snapshot = snapshot,
                            stateLabel = stateLabel,
                            orbSize = 156.dp
                        )

                        VoiceActivityIndicators(snapshot = snapshot)

                        snapshot.pendingConfirmation?.let { pending ->
                            PendingConfirmationCard(
                                confirmation = pending,
                                onConfirm = onConfirmPendingCommand,
                                onCancel = onCancelPendingCommand
                            )
                        }

                        ControlDeck(
                            snapshot = snapshot,
                            enableAudioPlayback = enableAudioPlayback,
                            playbackVolume = playbackVolume,
                            onRequestMicPermission = onRequestMicPermission,
                            onStartService = onStartService,
                            onStopService = onStopService,
                            onStartConversation = onStartConversation,
                            onEndConversation = onEndConversation,
                            onInterruptResponse = onInterruptResponse,
                            onTogglePlayback = onTogglePlayback,
                            onVolumeChange = onVolumeChange
                        )

                        ConversationPreviewCard(
                            snapshot = snapshot,
                            onSendTextCommand = onSendTextCommand
                        )

                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingConfirmationCard(
    confirmation: PendingCommandConfirmation,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = AmberWarning.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, AmberWarning.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pending_confirmation_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.confirmation_title),
                style = MaterialTheme.typography.titleMedium,
                color = AmberWarning
            )
            Text(
                text = confirmation.summaryPtBr,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onConfirm,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("confirm_command_button")
                ) {
                    Text(stringResource(R.string.action_confirm_command))
                }
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .testTag("cancel_command_button")
                ) {
                    Text(stringResource(R.string.action_cancel_command))
                }
            }
        }
    }
}

@Composable
private fun TopHeaderBar(
    onOpenSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(
                text = stringResource(R.string.jarvis_title),
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.jarvis_subtitle),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        OutlinedButton(
            onClick = onOpenSettings,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("settings_button")
        ) {
            Icon(
                imageVector = Icons.Filled.Settings,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.action_settings),
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

@Composable
private fun AssistantStateStage(
    snapshot: AssistantUiSnapshot,
    stateLabel: String,
    orbSize: Dp
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        JarvisOrbVisualizer(
            state = snapshot.state,
            micLevel = snapshot.micLevel,
            stateLabel = stateLabel,
            orbSize = orbSize
        )

        Text(
            text = stateLabel,
            style = MaterialTheme.typography.headlineMedium,
            color = stateColorFor(snapshot.state),
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("assistant_state_text")
        )

        Text(
            text = snapshot.statusDetail ?: stringResource(R.string.prompt_quick_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusIndicatorsRow(snapshot: AssistantUiSnapshot) {
    val micText = when {
        !snapshot.hasMicPermission -> stringResource(R.string.status_mic_denied)
        snapshot.state == AssistantState.MICROPHONE_ERROR -> stringResource(R.string.status_mic_error)
        snapshot.micOwner == MicOwner.WAKE_DETECTOR -> stringResource(R.string.status_mic_wake)
        snapshot.micOwner == MicOwner.GEMINI_CONVERSATION -> stringResource(R.string.status_mic_conversation)
        snapshot.isServiceRunning -> stringResource(R.string.status_mic_active)
        else -> stringResource(R.string.status_mic_paused)
    }
    val micColor = when {
        !snapshot.hasMicPermission || snapshot.state == AssistantState.MICROPHONE_ERROR -> CoralError
        snapshot.micOwner != MicOwner.NONE -> TealSecondary
        snapshot.isServiceRunning -> CyanPrimary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val geminiText = when (snapshot.geminiState) {
        GeminiConnectionState.DISCONNECTED -> stringResource(R.string.status_gemini_disconnected)
        GeminiConnectionState.CONNECTING -> stringResource(R.string.status_gemini_connecting)
        GeminiConnectionState.CONNECTED -> stringResource(R.string.status_gemini_connected)
        GeminiConnectionState.DEMO_MODE -> stringResource(R.string.status_gemini_demo)
        GeminiConnectionState.ERROR -> stringResource(R.string.state_internet_error)
    }
    val geminiColor = when (snapshot.geminiState) {
        GeminiConnectionState.CONNECTED -> TealSecondary
        GeminiConnectionState.DEMO_MODE -> AmberWarning
        GeminiConnectionState.CONNECTING -> IndigoTertiary
        GeminiConnectionState.ERROR -> CoralError
        GeminiConnectionState.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val internetText = if (snapshot.isOnline) {
        stringResource(R.string.status_internet_online)
    } else {
        stringResource(R.string.status_internet_offline)
    }
    val internetColor = if (snapshot.isOnline) TealSecondary else CoralError

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        StatusPill(
            icon = if (snapshot.hasMicPermission && snapshot.micOwner != MicOwner.NONE) Icons.Filled.Mic else Icons.Filled.MicOff,
            label = micText,
            accent = micColor,
            tag = "mic_status_pill"
        )
        StatusPill(
            icon = if (snapshot.geminiState == GeminiConnectionState.DISCONNECTED) Icons.Filled.CloudOff else Icons.Filled.CloudDone,
            label = geminiText,
            accent = geminiColor,
            tag = "gemini_status_pill"
        )
        StatusPill(
            icon = if (snapshot.isOnline) Icons.Filled.Wifi else Icons.Filled.WifiOff,
            label = internetText,
            accent = internetColor,
            tag = "internet_status_pill"
        )
    }
}

@Composable
private fun VoiceActivityIndicators(snapshot: AssistantUiSnapshot) {
    val isListeningActive = snapshot.state == AssistantState.LISTENING ||
        snapshot.state == AssistantState.WAKE_WORD_DETECTED
    val isWakeStandby = snapshot.state == AssistantState.AWAITING_WAKE_WORD
    val listeningLabel = when {
        isListeningActive -> stringResource(R.string.indicator_listening_active)
        isWakeStandby -> stringResource(R.string.indicator_listening_standby)
        else -> stringResource(R.string.indicator_listening_inactive)
    }
    val listeningAccent = when {
        isListeningActive -> CyanPrimary
        isWakeStandby -> TealSecondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val isResponding = snapshot.state == AssistantState.RESPONDING
    val respondingLabel = if (isResponding) {
        stringResource(R.string.indicator_responding_active)
    } else {
        stringResource(R.string.indicator_responding_idle)
    }
    val respondingAccent = if (isResponding) TealSecondary else MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ActivityIndicatorCard(
            icon = Icons.Filled.Hearing,
            label = listeningLabel,
            highlighted = isListeningActive || isWakeStandby,
            accent = listeningAccent,
            tag = "listening_indicator",
            modifier = Modifier.weight(1f)
        )
        ActivityIndicatorCard(
            icon = Icons.Filled.GraphicEq,
            label = respondingLabel,
            highlighted = isResponding,
            accent = respondingAccent,
            tag = "responding_indicator",
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun ActivityIndicatorCard(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    accent: Color,
    tag: String,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (highlighted) {
            accent.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) accent.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outline
        ),
        modifier = modifier.testTag(tag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (highlighted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StatusPill(
    icon: ImageVector,
    label: String,
    accent: Color,
    tag: String
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.35f)),
        modifier = Modifier.testTag(tag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ControlDeck(
    snapshot: AssistantUiSnapshot,
    enableAudioPlayback: Boolean,
    playbackVolume: Float,
    onRequestMicPermission: () -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onStartConversation: () -> Unit,
    onEndConversation: () -> Unit,
    onInterruptResponse: () -> Unit,
    onTogglePlayback: () -> Unit,
    onVolumeChange: (Float) -> Unit
) {
    val isInConversation = snapshot.state in setOf(
        AssistantState.WAKE_WORD_DETECTED,
        AssistantState.CONNECTING_GEMINI,
        AssistantState.LISTENING,
        AssistantState.PROCESSING,
        AssistantState.RESPONDING
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!snapshot.hasMicPermission) {
                Button(
                    onClick = onRequestMicPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .testTag("grant_mic_button")
                ) {
                    Icon(Icons.Filled.Mic, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_grant_mic))
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onStartConversation,
                        enabled = !isInConversation,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("start_conversation_button")
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.action_start_conversation),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        onClick = onEndConversation,
                        enabled = isInConversation,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("end_conversation_button")
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.action_end_conversation),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = if (snapshot.isServiceRunning) onStopService else onStartService,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("toggle_service_button")
                    ) {
                        Icon(Icons.Filled.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (snapshot.isServiceRunning) {
                                stringResource(R.string.action_stop_service)
                            } else {
                                stringResource(R.string.action_start_service)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (snapshot.state == AssistantState.RESPONDING) {
                        FilledTonalButton(
                            onClick = onInterruptResponse,
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .testTag("interrupt_response_button")
                        ) {
                            Icon(Icons.Filled.PanTool, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.action_interrupt_response),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        onClick = onTogglePlayback,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("mute_toggle_button")
                    ) {
                        Icon(
                            imageVector = if (enableAudioPlayback) {
                                Icons.AutoMirrored.Filled.VolumeUp
                            } else {
                                Icons.AutoMirrored.Filled.VolumeOff
                            },
                            contentDescription = stringResource(R.string.action_toggle_mute),
                            tint = if (enableAudioPlayback) TealSecondary else CoralError
                        )
                    }
                    Slider(
                        value = if (enableAudioPlayback) playbackVolume else 0f,
                        onValueChange = { newVal ->
                            if (!enableAudioPlayback && newVal > 0f) {
                                onTogglePlayback()
                            }
                            onVolumeChange(newVal)
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("dashboard_volume_slider")
                    )
                }
            }
        }
    }
}

@Composable
private fun ConversationPreviewCard(
    snapshot: AssistantUiSnapshot,
    onSendTextCommand: (String) -> Unit
) {
    var draftText by rememberSaveable { mutableStateOf("") }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (snapshot.recentTurns.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    snapshot.recentTurns.takeLast(3).forEach { turn ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (turn.isUser) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = if (turn.isUser) "Você" else "Jarvis",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (turn.isUser) CyanPrimary else TealSecondary
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = turn.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = draftText,
                    onValueChange = { draftText = it },
                    placeholder = { Text(stringResource(R.string.prompt_send_text_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (draftText.isNotBlank()) {
                                onSendTextCommand(draftText)
                                draftText = ""
                            }
                        }
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("text_command_input")
                )

                IconButton(
                    onClick = {
                        if (draftText.isNotBlank()) {
                            onSendTextCommand(draftText)
                            draftText = ""
                        }
                    },
                    enabled = draftText.isNotBlank(),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("send_text_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(R.string.action_send_text),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun stateLabelFor(state: AssistantState): String {
    return when (state) {
        AssistantState.INITIALIZING -> stringResource(R.string.state_initializing)
        AssistantState.AWAITING_WAKE_WORD -> stringResource(R.string.state_awaiting_wake)
        AssistantState.WAKE_WORD_DETECTED -> stringResource(R.string.state_wake_detected)
        AssistantState.CONNECTING_GEMINI -> stringResource(R.string.state_connecting_gemini)
        AssistantState.LISTENING -> stringResource(R.string.state_listening)
        AssistantState.PROCESSING -> stringResource(R.string.state_processing)
        AssistantState.RESPONDING -> stringResource(R.string.state_responding)
        AssistantState.DISCONNECTED -> stringResource(R.string.state_disconnected)
        AssistantState.MICROPHONE_ERROR -> stringResource(R.string.state_mic_error)
        AssistantState.INTERNET_ERROR -> stringResource(R.string.state_internet_error)
    }
}

private fun stateColorFor(state: AssistantState): Color {
    return when (state) {
        AssistantState.AWAITING_WAKE_WORD,
        AssistantState.LISTENING -> CyanPrimary
        AssistantState.WAKE_WORD_DETECTED,
        AssistantState.RESPONDING -> TealSecondary
        AssistantState.CONNECTING_GEMINI -> IndigoTertiary
        AssistantState.PROCESSING -> AmberWarning
        AssistantState.MICROPHONE_ERROR,
        AssistantState.INTERNET_ERROR -> CoralError
        AssistantState.INITIALIZING,
        AssistantState.DISCONNECTED -> Color(0xFF94A3B8)
    }
}
