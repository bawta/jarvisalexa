package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AudioInputSourcePreference
import com.example.model.JarvisSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.jarvisDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "jarvis_settings"
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val WAKE_SENSITIVITY = floatPreferencesKey("wake_sensitivity")
        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val KEEP_WAKELOCK = booleanPreferencesKey("keep_screen_off_wakelock")
        val AUDIO_INPUT_SOURCE = stringPreferencesKey("audio_input_source")
        val ENABLE_PLAYBACK = booleanPreferencesKey("enable_audio_playback")
        val PLAYBACK_VOLUME = floatPreferencesKey("playback_volume")
    }

    val settingsFlow: Flow<JarvisSettings> = context.jarvisDataStore.data.map { prefs ->
        val sourceName = prefs[Keys.AUDIO_INPUT_SOURCE]
        val inputSource = AudioInputSourcePreference.entries.firstOrNull { it.name == sourceName }
            ?: AudioInputSourcePreference.VOICE_RECOGNITION

        JarvisSettings(
            wakeSensitivity = (prefs[Keys.WAKE_SENSITIVITY] ?: 0.55f).coerceIn(0.15f, 0.95f),
            autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: true,
            keepScreenOffWakeLock = prefs[Keys.KEEP_WAKELOCK] ?: true,
            audioInputSource = inputSource,
            enableAudioPlayback = prefs[Keys.ENABLE_PLAYBACK] ?: true,
            playbackVolume = (prefs[Keys.PLAYBACK_VOLUME] ?: 0.85f).coerceIn(0f, 1f)
        )
    }

    suspend fun setWakeSensitivity(value: Float) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.WAKE_SENSITIVITY] = value.coerceIn(0.15f, 0.95f)
        }
    }

    suspend fun setAutoStartOnBoot(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.AUTO_START_ON_BOOT] = enabled
        }
    }

    suspend fun setKeepScreenOffWakeLock(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.KEEP_WAKELOCK] = enabled
        }
    }

    suspend fun setAudioInputSource(source: AudioInputSourcePreference) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.AUDIO_INPUT_SOURCE] = source.name
        }
    }

    suspend fun setEnableAudioPlayback(enabled: Boolean) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.ENABLE_PLAYBACK] = enabled
        }
    }

    suspend fun setPlaybackVolume(volume: Float) {
        context.jarvisDataStore.edit { prefs ->
            prefs[Keys.PLAYBACK_VOLUME] = volume.coerceIn(0f, 1f)
        }
    }
}
