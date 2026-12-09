package com.example.ai

import android.util.Log
import com.example.commands.ToolCallOutcome
import com.example.commands.ToolCallRequest
import com.example.commands.VoiceCommandRegistry
import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AudioTranscriptionConfig
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.LiveServerContent
import com.google.firebase.ai.type.LiveServerGoAway
import com.google.firebase.ai.type.LiveServerSetupComplete
import com.google.firebase.ai.type.LiveServerToolCall
import com.google.firebase.ai.type.LiveServerToolCallCancellation
import com.google.firebase.ai.type.LiveServerUnknownMessage
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.RealtimeInputConfig
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.TextPart
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.activityDetectionConfig
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.liveGenerationConfig
import com.google.firebase.ai.type.realtimeInputConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * Integração oficial com Gemini Live via Firebase AI Logic (protegida por App Check).
 * - Não utiliza chave secreta no APK.
 * - Abre sessão WebSocket somente sob demanda após detecção da palavra de ativação.
 * - Usa gemini-4-live como modelo principal com fallback automático seguro para gemini-3.8-live
 *   em falhas transitórias ou de disponibilidade de modelo (nunca em erros 403/App Check).
 */
@OptIn(PublicPreviewAPI::class)
class FirebaseGeminiLiveRepository : AiRepository {

    companion object {
        private const val TAG = "FirebaseGeminiLive"
        const val PRIMARY_LIVE_MODEL = "gemini-4-live"
        const val FALLBACK_LIVE_MODEL = "gemini-3.8-live"
        private const val CONNECT_TIMEOUT_MS = 18_000L

        internal fun isNonRetryableAuthOrClientError(message: String?): Boolean {
            val lower = message.orEmpty().lowercase()
            return "app check" in lower ||
                "attestation" in lower ||
                Regex("\\b(?:400|401|403)\\b").containsMatchIn(lower)
        }

        internal fun formatUserErrorMessage(error: Throwable): String {
            val raw = error.message.orEmpty()
            val lower = raw.lowercase()
            return when {
                "app check" in lower || "403" in lower ->
                    "Falha de verificação App Check (403). Verifique o registro do app no Firebase."
                error is TimeoutCancellationException || "timeout" in lower ->
                    "Tempo esgotado ao conectar ao Gemini Live."
                "unknownhost" in lower || "network" in lower || "unable to resolve host" in lower ->
                    "Sem acesso à rede para alcançar o Gemini Live."
                else -> error.localizedMessage ?: "Falha na conexão com o Gemini Live."
            }
        }
    }

    override val isPlaceholderMode: Boolean = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionMutex = Mutex()
    private val _events = MutableSharedFlow<LiveSessionEvent>(extraBufferCapacity = 64)
    override val events: Flow<LiveSessionEvent> = _events.asSharedFlow()

    @Volatile
    private var activeSession: LiveSession? = null
    private var receiveJob: Job? = null

    private fun buildLiveModel(modelName: String, systemInstruction: String) =
        Firebase.ai(backend = GenerativeBackend.googleAI()).liveModel(
            modelName = modelName,
            generationConfig = liveGenerationConfig {
                responseModality = ResponseModality.AUDIO
                speechConfig = SpeechConfig(voice = Voice("KORE"))
                inputAudioTranscription = AudioTranscriptionConfig()
                outputAudioTranscription = AudioTranscriptionConfig()
                realtimeInputConfig = realtimeInputConfig {
                    activityHandling = RealtimeInputConfig.ActivityHandling.INTERRUPT
                    automaticActivityDetection = activityDetectionConfig {
                        silenceDurationMs = 700
                        prefixPaddingMs = 120
                    }
                }
            },
            tools = listOf(
                Tool.functionDeclarations(VoiceCommandRegistry.buildGeminiFunctionDeclarations())
            ),
            systemInstruction = content {
                text(systemInstruction)
            }
        )

    override suspend fun connect(systemInstruction: String) {
        sessionMutex.withLock {
            cleanupSessionLocked(emitDisconnected = false)

            var connectedModel = PRIMARY_LIVE_MODEL
            var session: LiveSession? = null
            var lastError: Throwable? = null

            try {
                JarvisDiagnostics.log(
                    DiagnosticLevel.INFO,
                    TAG,
                    "Abrindo sessão sob demanda no Gemini Live ($PRIMARY_LIVE_MODEL)."
                )
                session = withTimeout(CONNECT_TIMEOUT_MS) {
                    buildLiveModel(PRIMARY_LIVE_MODEL, systemInstruction).connect()
                }
            } catch (e: CancellationException) {
                if (e is TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    lastError = e
                    Log.w(TAG, "Timeout ao conectar $PRIMARY_LIVE_MODEL; tentando $FALLBACK_LIVE_MODEL", e)
                } else {
                    throw e
                }
            } catch (e: Exception) {
                if (isNonRetryableAuthOrClientError(e.message)) {
                    Log.e(TAG, "Erro não recuperável ao conectar Gemini Live", e)
                    JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, formatUserErrorMessage(e), e)
                    _events.emit(LiveSessionEvent.Error(formatUserErrorMessage(e)))
                    return
                }
                lastError = e
                Log.w(TAG, "Falha em $PRIMARY_LIVE_MODEL; tentando fallback $FALLBACK_LIVE_MODEL", e)
            }

            if (session == null) {
                connectedModel = FALLBACK_LIVE_MODEL
                try {
                    JarvisDiagnostics.log(
                        DiagnosticLevel.WARN,
                        TAG,
                        "Tentando fallback Gemini Live ($FALLBACK_LIVE_MODEL)."
                    )
                    session = withTimeout(CONNECT_TIMEOUT_MS) {
                        buildLiveModel(FALLBACK_LIVE_MODEL, systemInstruction).connect()
                    }
                } catch (e: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    val msg = formatUserErrorMessage(e)
                    Log.e(TAG, "Timeout no fallback Gemini Live", e)
                    JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, msg, e)
                    _events.emit(LiveSessionEvent.Error(msg))
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val chosenError = if (isNonRetryableAuthOrClientError(e.message)) e else (lastError ?: e)
                    val msg = formatUserErrorMessage(chosenError)
                    Log.e(TAG, "Falha ao conectar Gemini Live ($connectedModel)", e)
                    JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, msg, e)
                    _events.emit(LiveSessionEvent.Error(msg))
                    return
                }
            }

            activeSession = session
            JarvisDiagnostics.log(
                DiagnosticLevel.INFO,
                TAG,
                "Sessão Gemini Live conectada ($connectedModel)."
            )
            _events.emit(LiveSessionEvent.Connected)
            startReceiving(session)
        }
    }

    private fun startReceiving(session: LiveSession) {
        receiveJob?.cancel()
        receiveJob = scope.launch {
            val userTranscriptBuffer = StringBuilder()
            val modelTranscriptBuffer = StringBuilder()

            try {
                session.receive().collect { message ->
                    when (message) {
                        is LiveServerSetupComplete -> {
                            JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Setup da sessão Live confirmado.")
                        }

                        is LiveServerContent -> {
                            if (message.interrupted) {
                                modelTranscriptBuffer.clear()
                                _events.emit(LiveSessionEvent.Interrupted)
                            }

                            val inChunk = message.inputTranscription?.text
                            if (!inChunk.isNullOrEmpty()) {
                                userTranscriptBuffer.append(inChunk)
                            }

                            val outChunk = message.outputTranscription?.text
                            if (!outChunk.isNullOrEmpty()) {
                                modelTranscriptBuffer.append(outChunk)
                            }

                            val parts = message.content?.parts.orEmpty()
                            for (part in parts) {
                                when (part) {
                                    is InlineDataPart -> {
                                        if (part.mimeType.startsWith("audio/pcm", ignoreCase = true) &&
                                            part.inlineData.isNotEmpty()
                                        ) {
                                            _events.emit(LiveSessionEvent.AudioOutput24k(part.inlineData))
                                        }
                                    }

                                    is TextPart -> {
                                        if (!part.isThought && part.text.isNotBlank() &&
                                            modelTranscriptBuffer.isEmpty()
                                        ) {
                                            modelTranscriptBuffer.append(part.text)
                                        }
                                    }

                                    else -> Unit
                                }
                            }

                            if (message.turnComplete) {
                                val userText = userTranscriptBuffer.toString().trim()
                                if (userText.isNotEmpty()) {
                                    _events.emit(LiveSessionEvent.Transcript(isUser = true, text = userText))
                                }
                                userTranscriptBuffer.clear()

                                val modelText = modelTranscriptBuffer.toString().trim()
                                if (modelText.isNotEmpty()) {
                                    _events.emit(LiveSessionEvent.Transcript(isUser = false, text = modelText))
                                }
                                modelTranscriptBuffer.clear()

                                _events.emit(LiveSessionEvent.TurnComplete)
                            }
                        }

                        is LiveServerGoAway -> {
                            Log.w(TAG, "Servidor solicitou encerramento da sessão Live (${message.timeLeft})")
                            JarvisDiagnostics.log(
                                DiagnosticLevel.WARN,
                                TAG,
                                "Servidor encerrou sessão Live (GoAway)."
                            )
                            activeSession = null
                            try {
                                if (!session.isClosed()) {
                                    session.close()
                                }
                            } catch (_: Exception) {
                            }
                            _events.emit(LiveSessionEvent.Disconnected)
                            return@collect
                        }

                        is LiveServerToolCall -> {
                            val calls = message.functionCalls.map { part ->
                                ToolCallRequest(
                                    callId = part.id,
                                    name = part.name,
                                    args = part.args
                                )
                            }
                            if (calls.isNotEmpty()) {
                                _events.emit(LiveSessionEvent.ToolCallsRequested(calls))
                            }
                        }

                        is LiveServerToolCallCancellation -> {
                            if (message.functionIds.isNotEmpty()) {
                                _events.emit(LiveSessionEvent.ToolCallsCancelled(message.functionIds))
                            }
                        }

                        is LiveServerUnknownMessage -> Unit
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Erro durante recepção do fluxo Gemini Live", e)
                val msg = formatUserErrorMessage(e)
                JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, msg, e)
                _events.emit(LiveSessionEvent.Error(msg))
            } finally {
                userTranscriptBuffer.clear()
                modelTranscriptBuffer.clear()
            }
        }
    }

    override suspend fun sendAudioChunk16k(pcm16Le: ByteArray, bytesRead: Int) {
        val session = activeSession ?: return
        if (bytesRead <= 0 || session.isClosed()) return
        try {
            val payload = if (bytesRead == pcm16Le.size) pcm16Le else pcm16Le.copyOf(bytesRead)
            session.sendAudioRealtime(InlineData(payload, "audio/pcm"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao enviar áudio 16 kHz para Gemini Live", e)
            _events.emit(LiveSessionEvent.Error(formatUserErrorMessage(e)))
        }
    }

    override suspend fun sendTextTurn(text: String) {
        val session = activeSession ?: return
        val clean = text.trim()
        if (clean.isEmpty() || session.isClosed()) return
        try {
            _events.emit(LiveSessionEvent.Transcript(isUser = true, text = clean))
            session.send(clean, turnComplete = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao enviar comando em texto para Gemini Live", e)
            _events.emit(LiveSessionEvent.Error(formatUserErrorMessage(e)))
        }
    }

    override suspend fun sendToolResponses(responses: List<ToolCallOutcome>) {
        if (responses.isEmpty()) return
        val session = activeSession ?: return
        if (session.isClosed()) return
        try {
            val parts = responses.map { outcome ->
                FunctionResponsePart(
                    name = outcome.functionName,
                    response = outcome.responseJson,
                    id = outcome.callId
                )
            }
            session.sendFunctionResponse(parts)
            JarvisDiagnostics.log(
                DiagnosticLevel.INFO,
                TAG,
                "Respostas de função enviadas ao Gemini Live (${parts.size})."
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao enviar resposta de função ao Gemini Live", e)
            JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, "Falha ao responder ferramenta: ${e.message}", e)
        }
    }

    override suspend fun endUserSpeechTurn() {
        // VAD automático do Gemini Live detecta o fim da fala continuamente.
    }

    override suspend fun interruptTurn() {
        val session = activeSession ?: return
        if (session.isClosed()) return
        _events.emit(LiveSessionEvent.Interrupted)
    }

    override suspend fun disconnect() {
        sessionMutex.withLock {
            cleanupSessionLocked(emitDisconnected = true)
        }
    }

    private suspend fun cleanupSessionLocked(emitDisconnected: Boolean) {
        receiveJob?.cancel()
        receiveJob = null
        val session = activeSession
        activeSession = null
        if (session != null) {
            try {
                if (!session.isClosed()) {
                    session.close()
                }
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Sessão Gemini Live encerrada.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Aviso ao fechar LiveSession", e)
            }
            if (emitDisconnected) {
                _events.emit(LiveSessionEvent.Disconnected)
            }
        } else if (emitDisconnected) {
            _events.emit(LiveSessionEvent.Disconnected)
        }
    }
}
