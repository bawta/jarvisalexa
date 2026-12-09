package com.example.ai

import kotlinx.coroutines.flow.Flow

sealed interface LiveSessionEvent {
    data object Connected : LiveSessionEvent
    data class AudioOutput24k(val pcm16LeBytes: ByteArray) : LiveSessionEvent
    data class Transcript(
        val isUser: Boolean,
        val text: String,
        val isPlaceholder: Boolean = false
    ) : LiveSessionEvent

    data object Interrupted : LiveSessionEvent
    data object TurnComplete : LiveSessionEvent
    data object Disconnected : LiveSessionEvent
    data class Error(val message: String) : LiveSessionEvent
}

interface AiRepository {
    val isPlaceholderMode: Boolean
    val events: Flow<LiveSessionEvent>

    suspend fun connect(systemInstruction: String)
    suspend fun sendAudioChunk16k(pcm16Le: ByteArray, bytesRead: Int)
    suspend fun sendTextTurn(text: String)
    suspend fun endUserSpeechTurn()
    suspend fun disconnect()

    companion object {
        const val JARVIS_SYSTEM_INSTRUCTION_PT_BR =
            "Você é Jarvis, uma assistente virtual de voz. Comunique-se sempre em português brasileiro natural. " +
                "Entenda comandos falados em português brasileiro e responda em português brasileiro. " +
                "Use frases claras, naturais e objetivas. Não mude para inglês espontaneamente. " +
                "Seu objetivo é conversar por voz e ajudar o usuário."
    }
}
