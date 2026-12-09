package com.example.ai

import com.example.commands.ToolCallOutcome
import com.example.commands.ToolCallRequest
import kotlinx.coroutines.flow.Flow

sealed interface LiveSessionEvent {
    data object Connected : LiveSessionEvent
    data class AudioOutput24k(val pcm16LeBytes: ByteArray) : LiveSessionEvent
    data class Transcript(
        val isUser: Boolean,
        val text: String,
        val isPlaceholder: Boolean = false
    ) : LiveSessionEvent

    data class ToolCallsRequested(val calls: List<ToolCallRequest>) : LiveSessionEvent
    data class ToolCallsCancelled(val callIds: List<String>) : LiveSessionEvent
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
    suspend fun sendToolResponses(responses: List<ToolCallOutcome>) {}
    suspend fun endUserSpeechTurn()
    suspend fun interruptTurn()
    suspend fun disconnect()

    companion object {
        const val JARVIS_SYSTEM_INSTRUCTION_PT_BR =
            "Você é Jarvis, assistente virtual pessoal. Responda sempre em português brasileiro, " +
                "com naturalidade, clareza e educação. Seja objetivo quando o usuário fizer " +
                "perguntas simples e mais detalhado quando necessário."
    }
}
