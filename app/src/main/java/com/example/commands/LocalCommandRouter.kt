package com.example.commands

sealed interface LocalCommandResult {
    data object NotHandled : LocalCommandResult
    data class Handled(
        val actionDescription: String,
        val shouldEndConversation: Boolean = false,
        val togglePlaybackMute: Boolean? = null,
        val confirmPendingAction: Boolean? = null
    ) : LocalCommandResult
}

/**
 * Camada determinística de comandos locais em pt-BR (sem modelos pesados no aparelho).
 * Permite interceptar encerramento imediato, controle instantâneo de áudio e confirmação
 * explícita de ações sensíveis antes de qualquer execução.
 */
class LocalCommandRouter {

    fun tryHandle(rawText: String): LocalCommandResult {
        val normalized = rawText
            .trim()
            .lowercase()
            .replace(Regex("[.,!?;:]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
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

            "confirmar",
            "sim confirmo",
            "pode confirmar",
            "confirmar ação" -> LocalCommandResult.Handled(
                actionDescription = "Confirmação explícita recebida do usuário.",
                confirmPendingAction = true
            )

            "cancelar ação",
            "não confirmar",
            "cancelar confirmação" -> LocalCommandResult.Handled(
                actionDescription = "Ação sensível cancelada pelo usuário.",
                confirmPendingAction = false
            )

            else -> LocalCommandResult.NotHandled
        }
    }
}
