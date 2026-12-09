package com.example.ai

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.math.PI
import kotlin.math.sin

/**
 * Implementação de demonstração usada quando o Firebase AI Logic não está habilitado.
 * Mantém o contrato completo de sessão sob demanda e áudio PCM 24 kHz sem chaves de API no APK.
 */
class PlaceholderGeminiLiveRepository : AiRepository {

    override val isPlaceholderMode: Boolean = true

    private val _events = MutableSharedFlow<LiveSessionEvent>(extraBufferCapacity = 16)
    override val events: Flow<LiveSessionEvent> = _events.asSharedFlow()

    private var connected = false
    private var accumulatedAudioBytes = 0L

    override suspend fun connect(systemInstruction: String) {
        delay(280)
        connected = true
        accumulatedAudioBytes = 0L
        _events.emit(LiveSessionEvent.Connected)
        _events.emit(
            LiveSessionEvent.Transcript(
                isUser = false,
                text = "[Exemplo local — requer Firebase] Sessão iniciada em pt-BR. Pode falar.",
                isPlaceholder = true
            )
        )
        _events.emit(LiveSessionEvent.AudioOutput24k(synthesizeChimePcm24k(freqHz = 587.33, durationMs = 140)))
        _events.emit(LiveSessionEvent.TurnComplete)
    }

    override suspend fun sendAudioChunk16k(pcm16Le: ByteArray, bytesRead: Int) {
        if (!connected || bytesRead <= 0) return
        // Contabiliza apenas a duração recebida; nunca acumula áudio em memória.
        accumulatedAudioBytes = (accumulatedAudioBytes + bytesRead).coerceAtMost(1_000_000L)
    }

    override suspend fun sendTextTurn(text: String) {
        if (!connected || text.isBlank()) return
        _events.emit(LiveSessionEvent.Transcript(isUser = true, text = text.trim()))
        delay(320)
        val reply = "[Exemplo local — requer Firebase] Recebi sua mensagem: \"${text.trim()}\". " +
            "Quando o Firebase AI Logic for ativado, responderei por voz pelo Gemini Live em português brasileiro."
        _events.emit(LiveSessionEvent.Transcript(isUser = false, text = reply, isPlaceholder = true))
        _events.emit(LiveSessionEvent.AudioOutput24k(synthesizeChimePcm24k(freqHz = 783.99, durationMs = 180)))
        _events.emit(LiveSessionEvent.TurnComplete)
    }

    override suspend fun endUserSpeechTurn() {
        if (!connected) return
        val durationSec = accumulatedAudioBytes / (16_000.0 * 2.0)
        accumulatedAudioBytes = 0L
        delay(280)
        val reply = if (durationSec >= 0.3) {
            "[Exemplo local — requer Firebase] Áudio de ${"%.1f".format(durationSec)}s capturado em 16 kHz PCM. " +
                "Ative o Firebase AI Logic para obter respostas reais por voz do Gemini Live."
        } else {
            "[Exemplo local — requer Firebase] Estou ouvindo em português brasileiro. " +
                "Ative o Firebase AI Logic para conversar com o Gemini Live."
        }
        _events.emit(LiveSessionEvent.Transcript(isUser = false, text = reply, isPlaceholder = true))
        _events.emit(LiveSessionEvent.AudioOutput24k(synthesizeChimePcm24k(freqHz = 659.25, durationMs = 180)))
        _events.emit(LiveSessionEvent.TurnComplete)
    }

    override suspend fun interruptTurn() {
        if (!connected) return
        _events.emit(LiveSessionEvent.Interrupted)
    }

    override suspend fun disconnect() {
        connected = false
        accumulatedAudioBytes = 0L
        _events.emit(LiveSessionEvent.Disconnected)
    }

    /**
     * Gera um sinal curto em PCM 16-bit, 24 kHz, little-endian para validar o fluxo de saída AudioTrack.
     */
    private fun synthesizeChimePcm24k(freqHz: Double, durationMs: Int): ByteArray {
        val sampleRate = 24_000
        val totalSamples = (sampleRate * durationMs) / 1000
        val pcm = ByteArray(totalSamples * 2)
        val fadeSamples = (totalSamples / 5).coerceAtLeast(1)

        for (i in 0 until totalSamples) {
            val env = when {
                i < fadeSamples -> i.toDouble() / fadeSamples
                i > totalSamples - fadeSamples -> (totalSamples - i).toDouble() / fadeSamples
                else -> 1.0
            }
            val value = (sin(2.0 * PI * freqHz * i / sampleRate) * 0.18 * env * Short.MAX_VALUE)
                .toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            pcm[i * 2] = (value and 0xFF).toByte()
            pcm[i * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return pcm
    }
}
