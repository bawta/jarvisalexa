package com.example.commands

sealed interface LocalCommandResult {
    data object NotHandled : LocalCommandResult
    data class Handled(
        val actionDescription: String,
        val shouldEndConversation: Boolean = false,
        val togglePlaybackMute: Boolean? = null
    ) : LocalCommandResult
}

/**
 * Camada estrutural de comandos locais em pt-BR (sem modelos pesados no aparelho).
 * Permite interceptar ações determinísticas antes de encaminhar ao Gemini Live.
 */
class LocalCommandRouter {

    fun tryHandle(rawText: String): LocalCommandResult {
        val normalized = rawText.trim().lowercase()
        if (normalized.isEmpty()) return LocalCommandResult.NotHandled

        return when (normalized) {
            "encerrar conversa",
            "parar conversa",
            "tchau jarvis",
            "até logo jarvis" -> LocalCommandResult.Handled(
                actionDescription = "Encerrando conversa local por comando de voz.",
                shouldEndConversation = true
            )

            "silenciar áudio",
            "mutar áudio",
            "modo silencioso" -> LocalCommandResult.Handled(
                actionDescription = "Reprodução de áudio silenciada localmente.",
                togglePlaybackMute = false
            )

            "ativar áudio",
            "desmutar áudio" -> LocalCommandResult.Handled(
                actionDescription = "Reprodução de áudio ativada localmente.",
                togglePlaybackMute = true
            )

            else -> LocalCommandResult.NotHandled
        }
    }
}
