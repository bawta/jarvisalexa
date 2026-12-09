package com.example.service

import android.content.Context
import com.example.ai.AiRepository
import com.example.ai.FirebaseGeminiLiveRepository
import com.example.ai.LiveSessionEvent
import com.example.audio.AudioCaptureManager
import com.example.audio.AudioCapturePort
import com.example.audio.AudioPlaybackManager
import com.example.commands.CommandPermission
import com.example.commands.ConnectionStatusInfo
import com.example.commands.LocalCommandResult
import com.example.commands.LocalCommandRouter
import com.example.commands.SettingApplyResult
import com.example.commands.VoiceCommandBridge
import com.example.commands.VoiceCommandExecutor
import com.example.commands.VoiceCommandRegistry
import com.example.data.SettingsRepository
import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import com.example.model.AssistantState
import com.example.model.AssistantUiSnapshot
import com.example.model.AudioInputSourcePreference
import com.example.model.ConversationTurn
import com.example.model.GeminiConnectionState
import com.example.model.JarvisScreenTarget
import com.example.model.JarvisSettings
import com.example.model.MicOwner
import com.example.model.PendingCommandConfirmation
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Orquestrador central de baixo consumo para o ciclo completo do Jarvis:
 * 1. O serviço inicia.
 * 2. Sherpa-ONNX aguarda "Jarvis" (MicOwner.WAKE_DETECTOR).
 * 3. A palavra é reconhecida.
 * 4. O detector pausa e libera o microfone (MicOwner.NONE).
 * 5. Gemini Live conecta sob demanda.
 * 6-8. Usuário fala em 16 kHz e ouve respostas em 24 kHz (MicOwner.GEMINI_CONVERSATION).
 * 9-11. Encerramento manual ou por inatividade fecha Gemini Live e libera todos os recursos.
 * 12. Sherpa-ONNX volta a aguardar automaticamente.
 */
class JarvisCoordinator private constructor(
    context: Context,
    private val aiRepository: AiRepository,
    private val wakeEngine: WakeWordEngine,
    private val audioCapture: AudioCapturePort,
    private val silenceWarningDelayMs: Long = DEFAULT_SILENCE_WARNING_DELAY_MS,
    private val inactivityTimeoutMs: Long = DEFAULT_INACTIVITY_TIMEOUT_MS,
    private val errorResumeDelayMs: Long = DEFAULT_ERROR_RESUME_DELAY_MS
) {

    companion object {
        private const val TAG = "JarvisCoordinator"
        private const val MAX_PREVIEW_TURNS = 6
        private const val MAX_MIC_RECOVERY_ATTEMPTS = 3
        private const val DEFAULT_SILENCE_WARNING_DELAY_MS = 12_000L
        private const val DEFAULT_INACTIVITY_TIMEOUT_MS = 45_000L
        private const val DEFAULT_ERROR_RESUME_DELAY_MS = 3_000L
        private const val SPEECH_RMS_THRESHOLD = 0.06f

        @Volatile
        private var instance: JarvisCoordinator? = null

        fun getInstance(context: Context): JarvisCoordinator {
            return instance ?: synchronized(this) {
                instance ?: JarvisCoordinator(
                    context = context.applicationContext,
                    aiRepository = FirebaseGeminiLiveRepository(),
                    wakeEngine = SherpaCompatibleWakeEngine(context.applicationContext),
                    audioCapture = AudioCaptureManager()
                ).also { instance = it }
            }
        }

        internal fun createForTest(
            context: Context,
            aiRepository: AiRepository,
            wakeEngine: WakeWordEngine = SherpaCompatibleWakeEngine(context.applicationContext),
            audioCapture: AudioCapturePort = AudioCaptureManager(),
            silenceWarningDelayMs: Long = DEFAULT_SILENCE_WARNING_DELAY_MS,
            inactivityTimeoutMs: Long = DEFAULT_INACTIVITY_TIMEOUT_MS,
            errorResumeDelayMs: Long = DEFAULT_ERROR_RESUME_DELAY_MS
        ): JarvisCoordinator {
            return JarvisCoordinator(
                context = context.applicationContext,
                aiRepository = aiRepository,
                wakeEngine = wakeEngine,
                audioCapture = audioCapture,
                silenceWarningDelayMs = silenceWarningDelayMs,
                inactivityTimeoutMs = inactivityTimeoutMs,
                errorResumeDelayMs = errorResumeDelayMs
            )
        }
    }

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settingsRepository = SettingsRepository(appContext)
    private val networkMonitor = NetworkMonitor(appContext)
    private val audioPlayback = AudioPlaybackManager(appContext)
    private val localCommands = LocalCommandRouter()
    private val commandExecutor = VoiceCommandExecutor(createCommandBridge())

    private val stateMutex = Mutex()
    private val sessionGen = AtomicLong(0L)
    private val turnIdGen = AtomicLong(1L)

    private var currentSettings = JarvisSettings()
    private var activeLoopJob: Job? = null
    private var recoveryJob: Job? = null
    private var connectJob: Job? = null
    private var inactivityJob: Job? = null
    private var pendingEndJob: Job? = null
    private var micRecoveryAttempts = 0
    private var pendingTextCommand: String? = null

    @Volatile
    private var lastTimerResetMs = 0L

    @Volatile
    private var lastUiMicLevel = 0f

    private val _snapshot = MutableStateFlow(
        AssistantUiSnapshot(
            state = AssistantState.INITIALIZING,
            geminiState = GeminiConnectionState.DISCONNECTED,
            micOwner = MicOwner.NONE,
            isOnline = networkMonitor.isOnline.value,
            hasMicPermission = SecurityPolicyGuard.hasRecordAudioPermission(appContext),
            isKwsModelBundled = wakeEngine.isModelBundled,
            isPlaceholderAiMode = aiRepository.isPlaceholderMode
        )
    )
    val snapshot: StateFlow<AssistantUiSnapshot> = _snapshot.asStateFlow()

    init {
        networkMonitor.start()
        observeSettings()
        observeNetwork()
        observeAiEvents()
        refreshPermissionState()
        JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "JarvisCoordinator inicializado (controle único de estado).")
    }

    private fun observeSettings() {
        scope.launch {
            settingsRepository.settingsFlow.collect { settings ->
                val previousSource = currentSettings.audioInputSource
                val previousPlayback = currentSettings.enableAudioPlayback
                currentSettings = settings

                audioPlayback.setVolume(if (settings.enableAudioPlayback) settings.playbackVolume else 0f)
                if (previousPlayback && !settings.enableAudioPlayback) {
                    audioPlayback.stop()
                }

                if (previousSource != settings.audioInputSource &&
                    _snapshot.value.isServiceRunning &&
                    _snapshot.value.state == AssistantState.AWAITING_WAKE_WORD
                ) {
                    JarvisDiagnostics.log(
                        DiagnosticLevel.INFO,
                        TAG,
                        "Fonte de áudio alterada para ${settings.audioInputSource}; reiniciando captura."
                    )
                    enterAwaitingWakeWord(sessionGen.get())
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
                    is LiveSessionEvent.Connected -> {
                        val current = _snapshot.value
                        if (current.state != AssistantState.CONNECTING_GEMINI &&
                            pendingTextCommand == null
                        ) {
                            aiRepository.disconnect()
                            return@collect
                        }

                        val activeGen = sessionGen.get()
                        _snapshot.update {
                            it.copy(
                                state = AssistantState.LISTENING,
                                geminiState = GeminiConnectionState.CONNECTED,
                                statusDetail = "Conversando via Gemini Live (pt-BR)"
                            )
                        }
                        resetInactivityTimer(force = true, expectedGen = activeGen)
                        startConversationAudioLoop(expectedGen = activeGen)

                        val queued = pendingTextCommand
                        pendingTextCommand = null
                        if (!queued.isNullOrBlank()) {
                            aiRepository.sendTextTurn(queued)
                        }
                    }

                    is LiveSessionEvent.AudioOutput24k -> {
                        if (!isConversationActive()) return@collect
                        resetInactivityTimer(force = true, expectedGen = sessionGen.get())
                        _snapshot.update {
                            it.copy(
                                state = AssistantState.RESPONDING,
                                statusDetail = "Jarvis está respondendo..."
                            )
                        }
                        if (currentSettings.enableAudioPlayback) {
                            audioPlayback.enqueue24k(event.pcm16LeBytes)
                        }
                    }

                    is LiveSessionEvent.Interrupted -> {
                        audioPlayback.stop()
                        if (isConversationActive()) {
                            resetInactivityTimer(force = true, expectedGen = sessionGen.get())
                            _snapshot.update {
                                it.copy(
                                    state = AssistantState.LISTENING,
                                    statusDetail = "Interrompido — ouvindo você..."
                                )
                            }
                        }
                    }

                    is LiveSessionEvent.TurnComplete -> {
                        if (isConversationActive()) {
                            resetInactivityTimer(force = true, expectedGen = sessionGen.get())
                            _snapshot.update {
                                it.copy(
                                    state = AssistantState.LISTENING,
                                    statusDetail = "Pode falar ou diga \"encerrar conversa\""
                                )
                            }
                        }
                    }

                    is LiveSessionEvent.Transcript -> {
                        appendBoundedTurn(
                            ConversationTurn(
                                id = turnIdGen.getAndIncrement(),
                                isUser = event.isUser,
                                text = event.text,
                                isPlaceholder = event.isPlaceholder
                            )
                        )
                        if (isConversationActive()) {
                            resetInactivityTimer(force = true, expectedGen = sessionGen.get())
                        }
                        if (event.isUser) {
                            handleSpokenLocalCommandIfMatched(event.text)
                        }
                    }

                    is LiveSessionEvent.ToolCallsRequested -> {
                        if (!isConversationActive()) return@collect
                        resetInactivityTimer(force = true, expectedGen = sessionGen.get())
                        scope.launch {
                            val outcomes = event.calls.map { call ->
                                commandExecutor.execute(call)
                            }
                            if (_snapshot.value.geminiState == GeminiConnectionState.CONNECTED) {
                                aiRepository.sendToolResponses(outcomes)
                            }
                        }
                    }

                    is LiveSessionEvent.ToolCallsCancelled -> {
                        val pendingId = _snapshot.value.pendingConfirmation?.id
                        if (pendingId != null && pendingId in event.callIds) {
                            _snapshot.update { it.copy(pendingConfirmation = null) }
                        }
                    }

                    is LiveSessionEvent.Error -> {
                        handleGeminiError(event.message)
                    }

                    is LiveSessionEvent.Disconnected -> {
                        val current = _snapshot.value
                        if (current.geminiState == GeminiConnectionState.CONNECTED ||
                            current.geminiState == GeminiConnectionState.CONNECTING ||
                            isConversationActive()
                        ) {
                            cleanupAfterGeminiEnded()
                        }
                    }
                }
            }
        }
    }

    private fun handleSpokenLocalCommandIfMatched(spokenText: String) {
        when (val localResult = localCommands.tryHandle(spokenText)) {
            is LocalCommandResult.Handled -> {
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, localResult.actionDescription)
                localResult.togglePlaybackMute?.let { enabled ->
                    if (!enabled) audioPlayback.stop()
                    scope.launch { settingsRepository.setEnableAudioPlayback(enabled) }
                }
                localResult.confirmPendingAction?.let { confirmed ->
                    if (confirmed) confirmPendingCommand() else cancelPendingCommand()
                }
                if (localResult.shouldEndConversation) {
                    endConversation()
                }
            }

            LocalCommandResult.NotHandled -> Unit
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
                micOwner = if (!granted) MicOwner.NONE else current.micOwner,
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
        val needsWakeStart = currentState == AssistantState.INITIALIZING ||
            currentState == AssistantState.DISCONNECTED ||
            currentState == AssistantState.MICROPHONE_ERROR ||
            currentState == AssistantState.INTERNET_ERROR ||
            (!audioCapture.isCapturing && !isConversationActive())

        if (needsWakeStart) {
            enterAwaitingWakeWord(sessionGen.incrementAndGet())
        }
    }

    fun onServiceStopped() {
        val myGen = sessionGen.incrementAndGet()
        recoveryJob?.cancel()
        recoveryJob = null
        connectJob?.cancel()
        connectJob = null
        inactivityJob?.cancel()
        inactivityJob = null
        pendingEndJob?.cancel()
        pendingEndJob = null
        pendingTextCommand = null

        val loopToStop = activeLoopJob
        activeLoopJob = null
        loopToStop?.cancel()
        audioCapture.release()
        audioPlayback.stop()
        wakeEngine.release()

        _snapshot.update {
            it.copy(
                isServiceRunning = false,
                state = AssistantState.DISCONNECTED,
                geminiState = GeminiConnectionState.DISCONNECTED,
                micOwner = MicOwner.NONE,
                micLevel = 0f,
                pendingConfirmation = null,
                statusDetail = "Serviço pausado e recursos liberados"
            )
        }

        scope.launch {
            stateMutex.withLock {
                if (sessionGen.get() != myGen) return@withLock
                try {
                    loopToStop?.join()
                    aiRepository.disconnect()
                } catch (_: Exception) {
                }
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Serviço encerrado e recursos liberados.")
            }
        }
    }

    fun triggerWakeWordManually() {
        if (!refreshPermissionState()) return
        startGeminiConversation()
    }

    fun startManualConversation() {
        if (!refreshPermissionState()) return
        startGeminiConversation()
    }

    fun confirmPendingCommand() {
        val pending = _snapshot.value.pendingConfirmation ?: return
        _snapshot.update { it.copy(pendingConfirmation = null) }
        scope.launch {
            val result = applyValidatedSetting(pending.settingKey, pending.rawValue)
            val statusMessage = when (result) {
                is SettingApplyResult.Applied -> "Confirmado: ${result.summaryPtBr}"
                is SettingApplyResult.Invalid -> result.message
            }
            JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, statusMessage)
            _snapshot.update { it.copy(statusDetail = statusMessage) }
            if (_snapshot.value.geminiState == GeminiConnectionState.CONNECTED) {
                aiRepository.sendTextTurn("[Sistema] Usuário confirmou a ação: $statusMessage")
            }
        }
    }

    fun cancelPendingCommand() {
        val pending = _snapshot.value.pendingConfirmation ?: return
        _snapshot.update {
            it.copy(
                pendingConfirmation = null,
                statusDetail = "Ação sensível cancelada pelo usuário"
            )
        }
        JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Ação sensível '${pending.settingKey}' cancelada pelo usuário.")
        if (_snapshot.value.geminiState == GeminiConnectionState.CONNECTED) {
            scope.launch {
                aiRepository.sendTextTurn("[Sistema] Usuário recusou a alteração '${pending.summaryPtBr}'.")
            }
        }
    }

    fun consumeScreenNavigation() {
        _snapshot.update { it.copy(pendingScreenNavigation = null) }
    }

    fun sendTextCommand(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        when (val localResult = localCommands.tryHandle(clean)) {
            is LocalCommandResult.Handled -> {
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, localResult.actionDescription)
                appendBoundedTurn(
                    ConversationTurn(
                        id = turnIdGen.getAndIncrement(),
                        isUser = true,
                        text = clean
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
                    if (!enabled) audioPlayback.stop()
                    scope.launch { settingsRepository.setEnableAudioPlayback(enabled) }
                }
                localResult.confirmPendingAction?.let { confirmed ->
                    if (confirmed) confirmPendingCommand() else cancelPendingCommand()
                }
                if (localResult.shouldEndConversation) {
                    endConversation()
                }
            }

            LocalCommandResult.NotHandled -> {
                if (_snapshot.value.geminiState == GeminiConnectionState.CONNECTED) {
                    resetInactivityTimer(force = true, expectedGen = sessionGen.get())
                    scope.launch {
                        aiRepository.sendTextTurn(clean)
                    }
                } else {
                    if (!networkMonitor.isOnline.value) {
                        handleOfflineAttempt("Sem internet para enviar mensagem ao Gemini Live.")
                        return
                    }
                    pendingTextCommand = clean
                    startGeminiConversation()
                }
            }
        }
    }

    fun endConversation() {
        val myGen = sessionGen.incrementAndGet()
        recoveryJob?.cancel()
        recoveryJob = null
        inactivityJob?.cancel()
        inactivityJob = null
        connectJob?.cancel()
        connectJob = null
        pendingEndJob?.cancel()
        pendingEndJob = null
        pendingTextCommand = null
        audioPlayback.stop()

        val loopToStop = activeLoopJob
        activeLoopJob = null
        loopToStop?.cancel()
        audioCapture.release()

        val shouldResumeWake = _snapshot.value.isServiceRunning &&
            SecurityPolicyGuard.hasRecordAudioPermission(appContext)

        _snapshot.update {
            it.copy(
                geminiState = GeminiConnectionState.DISCONNECTED,
                micOwner = MicOwner.NONE,
                state = if (shouldResumeWake) AssistantState.INITIALIZING else AssistantState.DISCONNECTED,
                micLevel = 0f,
                pendingConfirmation = null,
                statusDetail = if (shouldResumeWake) "Encerrando sessão e retomando escuta..." else "Desconectado"
            )
        }

        scope.launch {
            stateMutex.withLock {
                try {
                    loopToStop?.join()
                    aiRepository.disconnect()
                } catch (_: Exception) {
                }
                if (sessionGen.get() != myGen) return@withLock
                if (_snapshot.value.isServiceRunning && SecurityPolicyGuard.hasRecordAudioPermission(appContext)) {
                    enterAwaitingWakeWordLocked(myGen)
                } else {
                    _snapshot.update {
                        it.copy(
                            state = AssistantState.DISCONNECTED,
                            geminiState = GeminiConnectionState.DISCONNECTED,
                            micOwner = MicOwner.NONE,
                            micLevel = 0f,
                            statusDetail = "Desconectado"
                        )
                    }
                }
            }
        }
    }

    fun interruptResponse() {
        if (!isConversationActive()) return
        audioPlayback.stop()
        resetInactivityTimer(force = true, expectedGen = sessionGen.get())
        _snapshot.update {
            it.copy(
                state = AssistantState.LISTENING,
                statusDetail = "Resposta interrompida — ouvindo você..."
            )
        }
        scope.launch {
            try {
                aiRepository.interruptTurn()
            } catch (_: Exception) {
            }
        }
    }

    private fun startGeminiConversation() {
        if (isConversationActive()) {
            JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Conversa Gemini Live já ativa; ignorando acionamento concorrente.")
            return
        }

        if (!networkMonitor.isOnline.value) {
            handleOfflineAttempt("Sem internet para conectar ao Gemini Live.")
            return
        }

        val myGen = sessionGen.incrementAndGet()
        recoveryJob?.cancel()
        recoveryJob = null
        connectJob?.cancel()
        inactivityJob?.cancel()

        val previousLoop = activeLoopJob
        activeLoopJob = null
        previousLoop?.cancel()
        audioCapture.release()

        _snapshot.update {
            it.copy(
                state = AssistantState.WAKE_WORD_DETECTED,
                micOwner = MicOwner.NONE,
                micLevel = 0f,
                statusDetail = "Palavra \"Jarvis\" reconhecida — abrindo Gemini Live..."
            )
        }

        connectJob = scope.launch {
            stateMutex.withLock {
                if (sessionGen.get() != myGen) return@withLock
                try {
                    // Garante que o detector Sherpa-ONNX parou e liberou o microfone antes de conectar.
                    previousLoop?.join()
                    audioPlayback.stop()
                    wakeEngine.release()

                    if (sessionGen.get() != myGen) return@withLock

                    _snapshot.update {
                        it.copy(
                            state = AssistantState.CONNECTING_GEMINI,
                            geminiState = GeminiConnectionState.CONNECTING,
                            micOwner = MicOwner.NONE,
                            micLevel = 0f,
                            statusDetail = "Conectando ao Gemini Live..."
                        )
                    }

                    aiRepository.connect(AiRepository.JARVIS_SYSTEM_INSTRUCTION_PT_BR)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    handleGeminiError(e.localizedMessage ?: "Falha ao iniciar sessão Gemini Live.")
                }
            }
        }
    }

    private fun startConversationAudioLoop(expectedGen: Long) {
        if (!SecurityPolicyGuard.hasRecordAudioPermission(appContext)) {
            return
        }

        scope.launch {
            stateMutex.withLock {
                if (sessionGen.get() != expectedGen) return@withLock
                if (_snapshot.value.geminiState != GeminiConnectionState.CONNECTED) return@withLock

                val previousLoop = activeLoopJob
                activeLoopJob = null
                previousLoop?.cancelAndJoin()
                audioCapture.release()

                _snapshot.update { it.copy(micOwner = MicOwner.GEMINI_CONVERSATION) }

                activeLoopJob = scope.launch {
                    audioCapture.runCaptureLoop(
                        sourcePreference = currentSettings.audioInputSource,
                        enableAec = true,
                        onFrame = { pcm, bytesRead, rms ->
                            if (sessionGen.get() != expectedGen) return@runCaptureLoop
                            val quantizedRms = if (rms < 0.04f) 0f else rms
                            if (kotlin.math.abs(quantizedRms - lastUiMicLevel) >= 0.08f) {
                                lastUiMicLevel = quantizedRms
                                _snapshot.update { it.copy(micLevel = quantizedRms) }
                            }
                            if (rms >= SPEECH_RMS_THRESHOLD) {
                                resetInactivityTimer(force = false, expectedGen = expectedGen)
                            }
                            if (_snapshot.value.geminiState == GeminiConnectionState.CONNECTED) {
                                aiRepository.sendAudioChunk16k(pcm, bytesRead)
                            }
                        },
                        onError = { errorMsg ->
                            scope.launch {
                                handleMicrophoneError(errorMsg)
                                try {
                                    stateMutex.withLock {
                                        aiRepository.disconnect()
                                    }
                                } catch (_: Exception) {
                                }
                            }
                        }
                    )
                }
            }
        }
    }

    private fun handleOfflineAttempt(message: String) {
        val myGen = sessionGen.incrementAndGet()
        JarvisDiagnostics.log(DiagnosticLevel.WARN, TAG, message)
        recoveryJob?.cancel()
        recoveryJob = null
        connectJob?.cancel()
        connectJob = null
        inactivityJob?.cancel()
        inactivityJob = null
        pendingTextCommand = null

        val loopToStop = activeLoopJob
        activeLoopJob = null
        loopToStop?.cancel()
        audioCapture.release()
        audioPlayback.stop()

        _snapshot.update {
            it.copy(
                state = AssistantState.INTERNET_ERROR,
                geminiState = GeminiConnectionState.ERROR,
                micOwner = MicOwner.NONE,
                micLevel = 0f,
                pendingConfirmation = null,
                statusDetail = message
            )
        }
        scope.launch {
            stateMutex.withLock {
                try {
                    loopToStop?.join()
                } catch (_: Exception) {
                }
                if (sessionGen.get() == myGen) {
                    scheduleReturnToStandbyAfterError(myGen)
                }
            }
        }
    }

    private fun handleGeminiError(message: String) {
        val myGen = sessionGen.incrementAndGet()
        JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, "Erro Gemini Live: $message")
        inactivityJob?.cancel()
        inactivityJob = null
        connectJob?.cancel()
        connectJob = null
        pendingTextCommand = null
        audioPlayback.stop()

        val loopToStop = activeLoopJob
        activeLoopJob = null
        loopToStop?.cancel()
        audioCapture.release()

        _snapshot.update {
            it.copy(
                state = AssistantState.INTERNET_ERROR,
                geminiState = GeminiConnectionState.ERROR,
                micOwner = MicOwner.NONE,
                micLevel = 0f,
                statusDetail = message
            )
        }

        scope.launch {
            stateMutex.withLock {
                try {
                    loopToStop?.join()
                    aiRepository.disconnect()
                } catch (_: Exception) {
                }
                if (sessionGen.get() == myGen) {
                    scheduleReturnToStandbyAfterError(myGen)
                }
            }
        }
    }

    private fun cleanupAfterGeminiEnded() {
        val myGen = sessionGen.incrementAndGet()
        inactivityJob?.cancel()
        inactivityJob = null
        connectJob?.cancel()
        connectJob = null
        pendingTextCommand = null
        audioPlayback.stop()

        val loopToStop = activeLoopJob
        activeLoopJob = null
        loopToStop?.cancel()
        audioCapture.release()

        _snapshot.update {
            it.copy(
                geminiState = GeminiConnectionState.DISCONNECTED,
                micOwner = MicOwner.NONE,
                micLevel = 0f,
                pendingConfirmation = null
            )
        }

        scope.launch {
            stateMutex.withLock {
                try {
                    loopToStop?.join()
                } catch (_: Exception) {
                }
                if (sessionGen.get() != myGen) return@withLock
                if (_snapshot.value.isServiceRunning && SecurityPolicyGuard.hasRecordAudioPermission(appContext)) {
                    enterAwaitingWakeWordLocked(myGen)
                } else {
                    _snapshot.update {
                        it.copy(
                            state = AssistantState.DISCONNECTED,
                            micOwner = MicOwner.NONE,
                            statusDetail = "Desconectado"
                        )
                    }
                }
            }
        }
    }

    private fun scheduleReturnToStandbyAfterError(expectedGen: Long) {
        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            delay(errorResumeDelayMs)
            if (sessionGen.get() != expectedGen) return@launch
            if (_snapshot.value.isServiceRunning && SecurityPolicyGuard.hasRecordAudioPermission(appContext)) {
                enterAwaitingWakeWord(expectedGen)
            } else {
                _snapshot.update {
                    it.copy(
                        state = AssistantState.DISCONNECTED,
                        geminiState = GeminiConnectionState.DISCONNECTED,
                        micOwner = MicOwner.NONE,
                        statusDetail = "Desconectado"
                    )
                }
            }
        }
    }

    private fun resetInactivityTimer(force: Boolean = true, expectedGen: Long) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastTimerResetMs) < 2_000L) {
            return
        }
        lastTimerResetMs = now
        inactivityJob?.cancel()
        inactivityJob = scope.launch {
            val warningDelay = silenceWarningDelayMs.coerceAtMost(inactivityTimeoutMs)
            delay(warningDelay)
            if (sessionGen.get() != expectedGen) return@launch
            if (_snapshot.value.state == AssistantState.LISTENING) {
                _snapshot.update {
                    it.copy(statusDetail = "Em silêncio — fale algo ou diga \"encerrar conversa\"")
                }
            }
            val remainingMs = (inactivityTimeoutMs - warningDelay).coerceAtLeast(1L)
            delay(remainingMs)
            if (sessionGen.get() == expectedGen && isConversationActive()) {
                JarvisDiagnostics.log(
                    DiagnosticLevel.INFO,
                    TAG,
                    "Encerrando sessão Gemini Live por silêncio prolongado (${inactivityTimeoutMs}ms)."
                )
                endConversation()
            }
        }
    }

    private fun enterAwaitingWakeWord(expectedGen: Long) {
        scope.launch {
            stateMutex.withLock {
                if (sessionGen.get() != expectedGen) return@withLock
                enterAwaitingWakeWordLocked(expectedGen)
            }
        }
    }

    private suspend fun enterAwaitingWakeWordLocked(expectedGen: Long) {
        if (!SecurityPolicyGuard.hasRecordAudioPermission(appContext)) {
            _snapshot.update {
                it.copy(
                    state = AssistantState.MICROPHONE_ERROR,
                    hasMicPermission = false,
                    micOwner = MicOwner.NONE,
                    micLevel = 0f
                )
            }
            return
        }

        recoveryJob?.cancel()
        val previousJob = activeLoopJob
        activeLoopJob = null
        previousJob?.cancelAndJoin()
        audioCapture.release()
        audioPlayback.stop()
        wakeEngine.reset()

        if (sessionGen.get() != expectedGen || !_snapshot.value.isServiceRunning) {
            return
        }

        _snapshot.update {
            it.copy(
                state = AssistantState.AWAITING_WAKE_WORD,
                geminiState = GeminiConnectionState.DISCONNECTED,
                micOwner = MicOwner.WAKE_DETECTOR,
                statusDetail = awaitingDetailText()
            )
        }

        val wakeTriggered = AtomicBoolean(false)
        var stableFrameCount = 0
        activeLoopJob = scope.launch {
            audioCapture.runCaptureLoop(
                sourcePreference = currentSettings.audioInputSource,
                enableAec = false,
                onFrame = { pcm, bytesRead, rms ->
                    if (sessionGen.get() != expectedGen || wakeTriggered.get()) {
                        return@runCaptureLoop
                    }
                    if (stableFrameCount < 30) {
                        stableFrameCount++
                        if (stableFrameCount == 30) {
                            micRecoveryAttempts = 0
                        }
                    }
                    if (lastUiMicLevel != 0f) {
                        lastUiMicLevel = 0f
                        _snapshot.update { it.copy(micLevel = 0f) }
                    }
                    val detected = wakeEngine.processPcm16kFrame(
                        pcm16Le = pcm,
                        bytesRead = bytesRead,
                        normalizedRms = rms,
                        sensitivity = currentSettings.wakeSensitivity
                    )
                    if (detected && wakeTriggered.compareAndSet(false, true)) {
                        JarvisDiagnostics.log(
                            DiagnosticLevel.INFO,
                            TAG,
                            "Palavra 'Jarvis' detectada localmente; iniciando Gemini Live."
                        )
                        scope.launch {
                            startGeminiConversation()
                        }
                    }
                },
                onError = { errorMsg ->
                    scope.launch {
                        handleMicrophoneError(errorMsg)
                    }
                }
            )
        }
    }

    private fun handleMicrophoneError(errorMsg: String) {
        val myGen = sessionGen.incrementAndGet()
        activeLoopJob?.cancel()
        activeLoopJob = null
        audioCapture.release()

        _snapshot.update {
            it.copy(
                state = AssistantState.MICROPHONE_ERROR,
                geminiState = GeminiConnectionState.DISCONNECTED,
                micOwner = MicOwner.NONE,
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
            if (sessionGen.get() == myGen &&
                _snapshot.value.isServiceRunning &&
                SecurityPolicyGuard.hasRecordAudioPermission(appContext)
            ) {
                enterAwaitingWakeWord(myGen)
            }
        }
    }

    private fun isConversationActive(): Boolean {
        return _snapshot.value.state in setOf(
            AssistantState.WAKE_WORD_DETECTED,
            AssistantState.CONNECTING_GEMINI,
            AssistantState.LISTENING,
            AssistantState.PROCESSING,
            AssistantState.RESPONDING
        )
    }

    private fun awaitingDetailText(): String {
        return if (wakeEngine.isModelBundled) {
            "Aguardando \"Jarvis\" localmente (Sherpa-ONNX int8)"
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

    private fun createCommandBridge(): VoiceCommandBridge {
        return object : VoiceCommandBridge {
            override fun hasPermission(permission: CommandPermission): Boolean {
                return when (permission) {
                    CommandPermission.NONE,
                    CommandPermission.INTERNAL_APP_NAVIGATION,
                    CommandPermission.APP_PREFERENCES_WRITE -> true

                    CommandPermission.ACCESS_NETWORK_STATE ->
                        SecurityPolicyGuard.hasAccessNetworkStatePermission(appContext)

                    CommandPermission.ACTIVE_SESSION_CONTROL -> isConversationActive()
                }
            }

            override fun readConnectionSnapshot(): ConnectionStatusInfo {
                val (validated, transport) = networkMonitor.inspectConnectionDetails()
                val snap = _snapshot.value
                return ConnectionStatusInfo(
                    isOnline = networkMonitor.isOnline.value,
                    isValidated = validated,
                    transport = transport,
                    geminiState = snap.geminiState.name,
                    assistantState = snap.state.name
                )
            }

            override fun requestOpenScreen(screen: JarvisScreenTarget): Boolean {
                _snapshot.update { it.copy(pendingScreenNavigation = screen) }
                return true
            }

            override suspend fun applyNonSensitiveSetting(key: String, value: String): SettingApplyResult {
                if (key !in VoiceCommandRegistry.NON_SENSITIVE_SETTING_KEYS) {
                    return SettingApplyResult.Invalid("Configuração '$key' requer confirmação explícita.")
                }
                return applyValidatedSetting(key, value)
            }

            override suspend fun applyConfirmedSensitiveSetting(key: String, value: String): SettingApplyResult {
                return applyValidatedSetting(key, value)
            }

            override fun enqueueSensitiveConfirmation(confirmation: PendingCommandConfirmation) {
                _snapshot.update {
                    it.copy(
                        pendingConfirmation = confirmation,
                        statusDetail = "Aguardando confirmação: ${confirmation.summaryPtBr}"
                    )
                }
            }

            override fun scheduleEndConversation(reason: String) {
                pendingEndJob?.cancel()
                pendingEndJob = scope.launch {
                    delay(250L)
                    if (isConversationActive()) {
                        endConversation()
                    }
                }
            }
        }
    }

    private suspend fun applyValidatedSetting(key: String, value: String): SettingApplyResult {
        return when (key) {
            VoiceCommandRegistry.KEY_PLAYBACK_VOLUME -> {
                val vol = value.toFloatOrNull()?.coerceIn(0f, 1f)
                    ?: return SettingApplyResult.Invalid("Volume inválido: $value")
                audioPlayback.setVolume(if (currentSettings.enableAudioPlayback) vol else 0f)
                settingsRepository.setPlaybackVolume(vol)
                SettingApplyResult.Applied("Volume ajustado para ${(vol * 100).toInt()}%")
            }

            VoiceCommandRegistry.KEY_PLAYBACK_ENABLED -> {
                val enabled = value.equals("true", ignoreCase = true)
                if (!enabled) audioPlayback.stop()
                audioPlayback.setVolume(if (enabled) currentSettings.playbackVolume else 0f)
                settingsRepository.setEnableAudioPlayback(enabled)
                SettingApplyResult.Applied(if (enabled) "Áudio de resposta ativado" else "Áudio de resposta silenciado")
            }

            VoiceCommandRegistry.KEY_WAKE_SENSITIVITY -> {
                val sens = value.toFloatOrNull()?.coerceIn(0.15f, 0.95f)
                    ?: return SettingApplyResult.Invalid("Sensibilidade inválida: $value")
                settingsRepository.setWakeSensitivity(sens)
                SettingApplyResult.Applied("Sensibilidade 'Jarvis' ajustada para ${(sens * 100).toInt()}%")
            }

            VoiceCommandRegistry.KEY_AUDIO_INPUT_SOURCE -> {
                val source = AudioInputSourcePreference.entries.firstOrNull {
                    it.name.equals(value, ignoreCase = true)
                } ?: return SettingApplyResult.Invalid("Fonte de áudio inválida: $value")
                settingsRepository.setAudioInputSource(source)
                SettingApplyResult.Applied("Fonte de microfone alterada para ${source.name}")
            }

            VoiceCommandRegistry.KEY_KEEP_WAKELOCK -> {
                val enabled = value.equals("true", ignoreCase = true)
                settingsRepository.setKeepScreenOffWakeLock(enabled)
                SettingApplyResult.Applied(
                    if (enabled) "Retenção com tela apagada ativada" else "Retenção com tela apagada desativada"
                )
            }

            VoiceCommandRegistry.KEY_AUTO_START_BOOT -> {
                val enabled = value.equals("true", ignoreCase = true)
                settingsRepository.setAutoStartOnBoot(enabled)
                SettingApplyResult.Applied(
                    if (enabled) "Início automático no boot ativado" else "Início automático no boot desativado"
                )
            }

            else -> SettingApplyResult.Invalid("Configuração desconhecida: $key")
        }
    }
}
