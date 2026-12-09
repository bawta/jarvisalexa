package com.example.ai

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.AudioTranscriptionConfig
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.InlineData
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.LiveServerContent
import com.google.firebase.ai.type.LiveServerGoAway
import com.google.firebase.ai.type.LiveSession
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.TextPart
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.liveGenerationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Integração oficial com Gemini Live via Firebase AI Logic (protegida por App Check).
 * Não utiliza chave secreta no APK e abre sessão WebSocket somente sob demanda.
 */
@OptIn(PublicPreviewAPI::class)
class FirebaseGeminiLiveRepository : AiRepository {

    companion object {
        private const val TAG = "FirebaseGeminiLive"
        private const val LIVE_MODEL_NAME = "gemini-3.1-flash-live-preview"
        private const val CONNECT_TIMEOUT_MS = 20_000L
    }

    override val isPlaceholderMode: Boolean = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _events = MutableSharedFlow<LiveSessionEvent>(extraBufferCapacity = 64)
    override val events: Flow<LiveSessionEvent> = _events.asSharedFlow()

    private var activeSession: LiveSession? = null
    private var receiveJob: Job? = null

    private fun buildLiveModel(systemInstruction: String) =
        Firebase.ai(backend = GenerativeBackend.googleAI()).liveModel(
            modelName = LIVE_MODEL_NAME,
            generationConfig = liveGenerationConfig {
                responseModality = ResponseModality.AUDIO
                speechConfig = SpeechConfig(voice = Voice("KORE"))
                inputAudioTranscription = AudioTranscriptionConfig()
                outputAudioTranscription = AudioTranscriptionConfig()
            },
            systemInstruction = content {
                text(systemInstruction)
            }
        )

    override suspend fun connect(systemInstruction: String) {
        disconnect()

        try {
            val model = buildLiveModel(systemInstruction)
            val session = withTimeout(CONNECT_TIMEOUT_MS) {
                model.connect()
            }
            activeSession = session
            _events.emit(LiveSessionEvent.Connected)
            startReceiving(session)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Tempo esgotado ao conectar no Gemini Live", e)
            _events.emit(
                LiveSessionEvent.Error("Tempo limite ao conectar ao Gemini Live. Tente novamente.")
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao conectar ao Gemini Live via Firebase AI Logic", e)
            _events.emit(
                LiveSessionEvent.Error(
                    e.localizedMessage ?: "Falha na conexão com o Gemini Live."
                )
            )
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
                            _events.emit(LiveSessionEvent.Disconnected)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Erro durante recepção do fluxo Gemini Live", e)
                _events.emit(
                    LiveSessionEvent.Error(
                        e.localizedMessage ?: "Sessão Gemini Live interrompida."
                    )
                )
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
            _events.emit(LiveSessionEvent.Error(e.localizedMessage ?: "Falha no envio de áudio."))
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
            _events.emit(LiveSessionEvent.Error(e.localizedMessage ?: "Falha ao enviar texto."))
        }
    }

    override suspend fun endUserSpeechTurn() {
        // VAD automático do Gemini Live detecta o fim da fala continuamente.
    }

    override suspend fun disconnect() {
        receiveJob?.cancel()
        receiveJob = null
        val session = activeSession
        activeSession = null
        if (session != null) {
            try {
                if (!session.isClosed()) {
                    session.close()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Aviso ao fechar LiveSession", e)
            }
        }
        _events.emit(LiveSessionEvent.Disconnected)
    }
}
