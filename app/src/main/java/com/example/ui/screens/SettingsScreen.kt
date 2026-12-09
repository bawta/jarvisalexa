package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.diagnostics.JarvisDiagnostics
import com.example.model.AudioInputSourcePreference
import com.example.model.JarvisSettings
import com.example.security.SecurityPolicyGuard
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TealSecondary
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: JarvisSettings,
    isKwsModelBundled: Boolean,
    onSensitivityChange: (Float) -> Unit,
    onAutoStartOnBootChange: (Boolean) -> Unit,
    onKeepWakeLockChange: (Boolean) -> Unit,
    onAudioSourceChange: (AudioInputSourcePreference) -> Unit,
    onPlaybackChange: (Boolean) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val deviceSummary = remember(context) { JarvisDiagnostics.readDeviceSummary(context) }
    val securityPosture = remember(context) { SecurityPolicyGuard.inspectPosture(context) }
    val recentLogs = remember(context) { JarvisDiagnostics.recentLogs().takeLast(5) }

    Scaffold(
        containerColor = ObsidianBg,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = ObsidianBg,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("settings_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                SettingsSectionCard(title = stringResource(R.string.settings_wake_section)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.settings_sensitivity_label),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = "${(settings.wakeSensitivity * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = settings.wakeSensitivity,
                        onValueChange = onSensitivityChange,
                        valueRange = 0.15f..0.95f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("sensitivity_slider")
                    )
                    Text(
                        text = stringResource(R.string.settings_sensitivity_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (isKwsModelBundled) {
                            stringResource(R.string.settings_kws_model_ready)
                        } else {
                            stringResource(R.string.settings_kws_model_missing)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isKwsModelBundled) TealSecondary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                SettingsSectionCard(title = stringResource(R.string.settings_audio_section)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = settings.audioInputSource == AudioInputSourcePreference.VOICE_RECOGNITION,
                            onClick = { onAudioSourceChange(AudioInputSourcePreference.VOICE_RECOGNITION) },
                            label = { Text(stringResource(R.string.settings_audio_source_voice)) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("source_voice_chip")
                        )
                        FilterChip(
                            selected = settings.audioInputSource == AudioInputSourcePreference.VOICE_COMMUNICATION,
                            onClick = { onAudioSourceChange(AudioInputSourcePreference.VOICE_COMMUNICATION) },
                            label = { Text(stringResource(R.string.settings_audio_source_comm)) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("source_comm_chip")
                        )
                        FilterChip(
                            selected = settings.audioInputSource == AudioInputSourcePreference.MIC,
                            onClick = { onAudioSourceChange(AudioInputSourcePreference.MIC) },
                            label = { Text(stringResource(R.string.settings_audio_source_mic)) },
                            modifier = Modifier
                                .weight(0.8f)
                                .testTag("source_mic_chip")
                        )
                    }

                    SettingsToggleRow(
                        title = stringResource(R.string.settings_playback_label),
                        subtitle = stringResource(R.string.settings_playback_desc),
                        checked = settings.enableAudioPlayback,
                        onCheckedChange = onPlaybackChange,
                        tag = "playback_switch"
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.settings_volume_label),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = "${(settings.playbackVolume * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = settings.playbackVolume,
                        onValueChange = onVolumeChange,
                        enabled = settings.enableAudioPlayback,
                        valueRange = 0f..1f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_volume_slider")
                    )
                }

                SettingsSectionCard(title = stringResource(R.string.settings_power_section)) {
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_wakelock_label),
                        subtitle = stringResource(R.string.settings_wakelock_desc),
                        checked = settings.keepScreenOffWakeLock,
                        onCheckedChange = onKeepWakeLockChange,
                        tag = "wakelock_switch"
                    )
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_boot_label),
                        subtitle = stringResource(R.string.settings_boot_desc),
                        checked = settings.autoStartOnBoot,
                        onCheckedChange = onAutoStartOnBootChange,
                        tag = "boot_switch"
                    )
                }

                SettingsSectionCard(title = stringResource(R.string.settings_architecture_section)) {
                    Text(
                        text = stringResource(R.string.settings_architecture_info),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "App Check ativo: ${securityPosture.usesAppCheck} • Chave fixa no APK: ${securityPosture.hasEmbeddedApiKey}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TealSecondary
                    )
                }

                SettingsSectionCard(title = stringResource(R.string.settings_diagnostics_section)) {
                    Text(
                        text = "Android ${deviceSummary.androidVersion} (API ${deviceSummary.sdkInt}) • ABIs: ${deviceSummary.supportedAbis}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "RAM livre: ${deviceSummary.availRamMb} MB / ${deviceSummary.totalRamMb} MB • Low-RAM: ${deviceSummary.isLowRamDevice}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (recentLogs.isNotEmpty()) {
                        recentLogs.forEach { entry ->
                            Text(
                                text = "[${entry.timestamp}] ${entry.level} ${entry.tag}: ${entry.message}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag(tag)
        )
    }
}
