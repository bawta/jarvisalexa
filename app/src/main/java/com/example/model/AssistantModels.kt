package com.example.model

enum class AssistantState {
    INITIALIZING,
    AWAITING_WAKE_WORD,
    WAKE_WORD_DETECTED,
    CONNECTING_GEMINI,
    LISTENING,
    PROCESSING,
    RESPONDING,
    DISCONNECTED,
    MICROPHONE_ERROR,
    INTERNET_ERROR
}

enum class GeminiConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DEMO_MODE,
    ERROR
}

enum class AudioInputSourcePreference {
    VOICE_RECOGNITION,
    VOICE_COMMUNICATION,
    MIC
}

data class ConversationTurn(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val isPlaceholder: Boolean = false
)

data class JarvisSettings(
    val wakeSensitivity: Float = 0.55f,
    val autoStartOnBoot: Boolean = true,
    val keepScreenOffWakeLock: Boolean = true,
    val audioInputSource: AudioInputSourcePreference = AudioInputSourcePreference.VOICE_RECOGNITION,
    val enableAudioPlayback: Boolean = true,
    val playbackVolume: Float = 0.85f
)

enum class MicOwner {
    NONE,
    WAKE_DETECTOR,
    GEMINI_CONVERSATION
}

enum class JarvisScreenTarget {
    DASHBOARD,
    SETTINGS
}

data class PendingCommandConfirmation(
    val id: String,
    val commandName: String,
    val summaryPtBr: String,
    val settingKey: String,
    val rawValue: String
)

data class AssistantUiSnapshot(
    val state: AssistantState = AssistantState.INITIALIZING,
    val geminiState: GeminiConnectionState = GeminiConnectionState.DISCONNECTED,
    val micOwner: MicOwner = MicOwner.NONE,
    val isOnline: Boolean = true,
    val isServiceRunning: Boolean = false,
    val hasMicPermission: Boolean = false,
    val isKwsModelBundled: Boolean = false,
    val micLevel: Float = 0f,
    val isPlaceholderAiMode: Boolean = true,
    val statusDetail: String? = null,
    val recentTurns: List<ConversationTurn> = emptyList(),
    val pendingConfirmation: PendingCommandConfirmation? = null,
    val pendingScreenNavigation: JarvisScreenTarget? = null
)
