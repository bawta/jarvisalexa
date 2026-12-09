package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.model.AssistantUiSnapshot
import com.example.model.AudioInputSourcePreference
import com.example.model.JarvisSettings
import com.example.service.JarvisCoordinator
import com.example.service.WakeService
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val coordinator = JarvisCoordinator.getInstance(appContext)

    val uiSnapshot: StateFlow<AssistantUiSnapshot> = coordinator.snapshot

    val settings: StateFlow<JarvisSettings> = coordinator.settingsRepository.settingsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = JarvisSettings()
        )

    fun onPermissionsResult() {
        val hasMic = coordinator.refreshPermissionState()
        if (hasMic && !uiSnapshot.value.isServiceRunning) {
            WakeService.start(appContext)
        }
    }

    fun startWakeService() {
        if (coordinator.refreshPermissionState()) {
            WakeService.start(appContext)
        }
    }

    fun stopWakeService() {
        WakeService.stop(appContext)
    }

    fun startManualConversation() {
        if (coordinator.refreshPermissionState()) {
            if (!uiSnapshot.value.isServiceRunning) {
                WakeService.start(appContext)
            }
            coordinator.startManualConversation()
        }
    }

    fun triggerWakeSimulation() {
        if (coordinator.refreshPermissionState()) {
            if (!uiSnapshot.value.isServiceRunning) {
                WakeService.start(appContext)
            }
            coordinator.triggerWakeWordManually()
        }
    }

    fun endConversation() {
        coordinator.endConversation()
    }

    fun interruptResponse() {
        coordinator.interruptResponse()
    }

    fun confirmPendingCommand() {
        coordinator.confirmPendingCommand()
    }

    fun cancelPendingCommand() {
        coordinator.cancelPendingCommand()
    }

    fun consumeScreenNavigation() {
        coordinator.consumeScreenNavigation()
    }

    fun sendTextCommand(text: String) {
        coordinator.sendTextCommand(text)
    }

    fun setWakeSensitivity(value: Float) {
        viewModelScope.launch {
            coordinator.settingsRepository.setWakeSensitivity(value)
        }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        viewModelScope.launch {
            coordinator.settingsRepository.setAutoStartOnBoot(enabled)
        }
    }

    fun setKeepScreenOffWakeLock(enabled: Boolean) {
        viewModelScope.launch {
            coordinator.settingsRepository.setKeepScreenOffWakeLock(enabled)
        }
    }

    fun setAudioInputSource(source: AudioInputSourcePreference) {
        viewModelScope.launch {
            coordinator.settingsRepository.setAudioInputSource(source)
        }
    }

    fun setEnableAudioPlayback(enabled: Boolean) {
        viewModelScope.launch {
            coordinator.settingsRepository.setEnableAudioPlayback(enabled)
        }
    }

    fun setPlaybackVolume(volume: Float) {
        viewModelScope.launch {
            coordinator.settingsRepository.setPlaybackVolume(volume)
        }
    }
}
