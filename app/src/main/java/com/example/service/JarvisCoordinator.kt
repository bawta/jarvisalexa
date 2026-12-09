package com.example.service

import android.content.Context
import com.example.ai.AiRepository
import com.example.ai.FirebaseGeminiLiveRepository
import com.example.ai.LiveSessionEvent
import com.example.audio.AudioCaptureManager
import com.example.audio.AudioPlaybackManager
import com.example.commands.LocalCommandResult
import com.example.commands.LocalCommandRouter
import com.example.data.SettingsRepository
import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import com.example.model.AssistantState
import com.example.model.AssistantUiSnapshot
import com.example.model.ConversationTurn
import com.example.model.GeminiConnectionState
import com.example.model.JarvisSettings
import com.example.network.NetworkMonitor
import com.example.security.SecurityPolicyGuard
import com.example.wake.SherpaCompatibleWakeEngine
import com.example.wake.WakeWordEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordenador central de baixo consumo para o serviço de microfone e detector Sherpa-ONNX.
 * Nesta etapa, mantém Gemini desabilitado (ENABLE_GEMINI_FLOW = false), evitando capturas
 * simultâneas via cancelAndJoin + Mutex e realizando recuperação limitada de falhas de microfone.
 */
class JarvisCoordinator private constructor(context: Context) {

    companion object {
        private const val TAG = "JarvisCoordinator"
        private const val MAX_PREVIEW_TURNS = 6
        private const val MAX_MIC_RECOVERY_ATTEMPTS = 3
        private const val ENABLE_GEMINI_FLOW = false

        @Volatile
        private var instance: JarvisCoordinator? = null

        fun getInstance(context: Context): JarvisCoordinator {
            return instance ?: synchronized(this) {
                instance ?: JarvisCoordinator(context.applicationContext).also { instance = it }
            }
        }
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settingsRepository = SettingsRepository(appContext)
    private val networkMonitor = NetworkMonitor(appContext)
    private val audioCapture = AudioCaptureManager()
    private val audioPlayback = AudioPlaybackManager()
    private val wakeEngine: WakeWordEngine = SherpaCompatibleWakeEngine(appContext)
    private val localCommands = LocalCommandRouter()
    private val aiRepository: AiRepository = FirebaseGeminiLiveRepository()

    private val turnIdGen = AtomicLong(1L)
    private var currentSettings = JarvisSettings()
    private var activeLoopJob: Job? = null
    private var recoveryJob: Job? = null
    private var micRecoveryAttempts = 0

    private val _snapshot = MutableStateFlow(
        AssistantUiSnapshot(
            state = AssistantState.INITIALIZING,
            geminiState = GeminiConnectionState.DISCONNECTED,
            isOnline = networkMonitor.isOnline.value,
            hasMicPermission = SecurityPolicyGuard.hasRecordAudioPermission(appContext),
            isKwsModelBundled = wakeEngine.isModelBundled,
            isPlaceholderAiMode = false
        )
    )
    val snapshot: StateFlow<AssistantUiSnapshot> = _snapshot.asStateFlow()

    init {
        networkMonitor.start()
        observeSettings()
        observeNetwork()
        observeAiEvents()
        refreshPermissionState()
        JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "JarvisCoordinator inicializado.")
    }

    private fun observeSettings() {
        scope.launch {
            settingsRepository.settingsFlow.collect { settings ->
                val previousSource = currentSettings.audioInputSource
                currentSettings = settings
                if (previousSource != settings.audioInputSource &&
                    _snapshot.value.isServiceRunning &&
                    _snapshot.value.state == AssistantState.AWAITING_WAKE_WORD
                ) {
                    JarvisDiagnostics.log(
                        DiagnosticLevel.INFO,
                        TAG,
                        "Fonte de áudio alterada para ${settings.audioInputSource}; reiniciando captura."
                    )
                    enterAwaitingWakeWord()
                }
            }
        }
    }

    private fun observeNetwork() {
        scope.launch {
            networkMonitor.isOnline.collect { online ->
                _snapshot.update { it.copy(isOnline = online) }
            }
        }
    }

    private fun observeAiEvents() {
        scope.launch {
            aiRepository.events.collect { event ->
                when (event) {
                    is LiveSessionEvent.Disconnected -> {
                        audioPlayback.stop()
                        _snapshot.update {
                            it.copy(geminiState = GeminiConnectionState.DISCONNECTED)
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun refreshPermissionState(): Boolean {
        val granted = SecurityPolicyGuard.hasRecordAudioPermission(appContext)
        _snapshot.update { current ->
            val nextState = when {
                !granted -> AssistantState.MICROPHONE_ERROR
                current.state == AssistantState.INITIALIZING ||
                    current.state == AssistantState.MICROPHONE_ERROR -> AssistantState.DISCONNECTED
                else -> current.state
            }
            current.copy(
                hasMicPermission = granted,
                state = nextState,
                statusDetail = if (!granted) "Permissão de microfone pendente" else current.statusDetail
            )
        }
        return granted
    }

    fun onServiceStarted() {
        _snapshot.update { it.copy(isServiceRunning = true) }
        micRecoveryAttempts = 0
        if (!refreshPermissionState()) {
            return
        }
        val currentState = _snapshot.value.state
        if (currentState == AssistantState.INITIALIZING ||
            currentState == AssistantState.DISCONNECTED ||
            currentState == AssistantState.MICROPHONE_ERROR ||
            currentState == AssistantState.INTERNET_ERROR
        ) {
            enterAwaitingWakeWord()
        }
    }

    fun onServiceStopped() {
        // Liberação síncrona imediata do microfone ao encerrar o serviço.
        recoveryJob?.cancel()
        recoveryJob = null
        val jobToStop = activeLoopJob
        activeLoopJob = null
        jobToStop?.cancel()
        audioCapture.release()
        audioPlayback.stop()
        wakeEngine.release()

        _snapshot.update {
            it.copy(
                isServiceRunning = false,
                state = AssistantState.DISCONNECTED,
                geminiState = GeminiConnectionState.DISCONNECTED,
                micLevel = 0f,
                statusDetail = "Serviço pausado e microfone liberado"
            )
        }

        scope.launch {
            try {
                jobToStop?.join()
                aiRepository.disconnect()
            } catch (_: Exception) {
            }
            JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Serviço encerrado e recursos liberados.")
        }
    }

    fun triggerWakeWordManually() {
        handleWakeWordDetected()
    }

    fun startManualConversation() {
        if (!refreshPermissionState()) return
        if (!ENABLE_GEMINI_FLOW) {
            JarvisDiagnostics.log(
                DiagnosticLevel.INFO,
                TAG,
                "Início manual acionado; Gemini permanece desabilitado nesta etapa."
            )
            handleWakeWordDetected()
        }
    }

    fun sendTextCommand(text: String) {
        if (text.isBlank()) return

        when (val localResult = localCommands.tryHandle(text)) {
            is LocalCommandResult.Handled -> {
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, localResult.actionDescription)
                appendBoundedTurn(
                    ConversationTurn(
                        id = turnIdGen.getAndIncrement(),
                        isUser = true,
                        text = text.trim()
                    )
                )
                appendBoundedTurn(
                    ConversationTurn(
                        id = turnIdGen.getAndIncrement(),
                        isUser = false,
                        text = localResult.actionDescription
                    )
                )
                localResult.togglePlaybackMute?.let { enabled ->
                    scope.launch { settingsRepository.setEnableAudioPlayback(enabled) }
                }
                if (localResult.shouldEndConversation) {
                    endConversation()
                }
            }

            LocalCommandResult.NotHandled -> {
                appendBoundedTurn(
                    ConversationTurn(
                        id = turnIdGen.getAndIncrement(),
                        isUser = true,
                        text = text.trim()
                    )
                )
                appendBoundedTurn(
                    ConversationTurn(
                        id = turnIdGen.getAndIncrement(),
                        isUser = false,
                        text = "Modo local ativo (etapa Sherpa-ONNX + microfone). Gemini será conectado na próxima etapa."
                    )
                )
            }
        }
    }

    fun endConversation() {
        if (_snapshot.value.isServiceRunning && SecurityPolicyGuard.hasRecordAudioPermission(appContext)) {
            enterAwaitingWakeWord()
        } else {
            _snapshot.update {
                it.copy(
                    state = AssistantState.DISCONNECTED,
                    micLevel = 0f,
                    statusDetail = "Desconectado"
                )
            }
        }
    }

    private fun handleWakeWordDetected() {
        if (!refreshPermissionState()) return
        scope.launch {
            JarvisDiagnostics.log(
                DiagnosticLevel.INFO,
                TAG,
                "Palavra 'Jarvis' reconhecida localmente no serviço de microfone."
            )
            _snapshot.update {
                it.copy(
                    state = AssistantState.WAKE_WORD_DETECTED,
                    statusDetail = "Palavra \"Jarvis\" detectada localmente (Sherpa-ONNX)"
                )
            }
            delay(1200)
            if (_snapshot.value.isServiceRunning && _snapshot.value.state == AssistantState.WAKE_WORD_DETECTED) {
                _snapshot.update {
                    it.copy(
                        state = AssistantState.AWAITING_WAKE_WORD,
                        statusDetail = awaitingDetailText()
                    )
                }
            }
        }
    }

    private fun enterAwaitingWakeWord() {
        if (!SecurityPolicyGuard.hasRecordAudioPermission(appContext)) {
            _snapshot.update {
                it.copy(
                    state = AssistantState.MICROPHONE_ERROR,
                    hasMicPermission = false,
                    micLevel = 0f
                )
            }
            return
        }

        recoveryJob?.cancel()
        val previousJob = activeLoopJob
        activeLoopJob = scope.launch {
            // Aguarda encerramento completo da captura anterior antes de abrir outra.
            previousJob?.cancelAndJoin()
            audioPlayback.stop()
            wakeEngine.reset()

            _snapshot.update {
                it.copy(
                    state = AssistantState.AWAITING_WAKE_WORD,
                    geminiState = GeminiConnectionState.DISCONNECTED,
                    statusDetail = awaitingDetailText()
                )
            }

            var stableFrameCount = 0
            audioCapture.runCaptureLoop(
                sourcePreference = currentSettings.audioInputSource,
                onFrame = { pcm, bytesRead, rms ->
                    if (stableFrameCount < 30) {
                        stableFrameCount++
                        if (stableFrameCount == 30) {
                            micRecoveryAttempts = 0
                        }
                    }
                    _snapshot.update { it.copy(micLevel = rms) }
                    val detected = wakeEngine.processPcm16kFrame(
                        pcm16Le = pcm,
                        bytesRead = bytesRead,
                        normalizedRms = rms,
                        sensitivity = currentSettings.wakeSensitivity
                    )
                    if (detected) {
                        handleWakeWordDetected()
                    }
                },
                onError = { errorMsg ->
                    handleMicrophoneError(errorMsg)
                }
            )
        }
    }

    private fun handleMicrophoneError(errorMsg: String) {
        _snapshot.update {
            it.copy(
                state = AssistantState.MICROPHONE_ERROR,
                micLevel = 0f,
                statusDetail = errorMsg
            )
        }

        if (!_snapshot.value.isServiceRunning || !SecurityPolicyGuard.hasRecordAudioPermission(appContext)) {
            return
        }

        if (micRecoveryAttempts >= MAX_MIC_RECOVERY_ATTEMPTS) {
            JarvisDiagnostics.log(
                DiagnosticLevel.ERROR,
                TAG,
                "Limite de $MAX_MIC_RECOVERY_ATTEMPTS tentativas de recuperação de microfone atingido."
            )
            return
        }

        micRecoveryAttempts++
        val delayMs = 1500L * (1 shl (micRecoveryAttempts - 1))
        JarvisDiagnostics.log(
            DiagnosticLevel.WARN,
            TAG,
            "Agendando recuperação de microfone #$micRecoveryAttempts em ${delayMs}ms."
        )

        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            delay(delayMs)
            if (_snapshot.value.isServiceRunning && SecurityPolicyGuard.hasRecordAudioPermission(appContext)) {
                enterAwaitingWakeWord()
            }
        }
    }

    private fun awaitingDetailText(): String {
        return if (wakeEngine.isModelBundled) {
            "Sherpa-ONNX int8 ativo em 16 kHz (2 threads)"
        } else {
            "Monitorando microfone em 16 kHz"
        }
    }

    private fun appendBoundedTurn(turn: ConversationTurn) {
        _snapshot.update { current ->
            val updated = (current.recentTurns + turn).takeLast(MAX_PREVIEW_TURNS)
            current.copy(recentTurns = updated)
        }
    }
}
