package com.example.commands

import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import com.example.model.AudioInputSourcePreference
import com.example.model.JarvisScreenTarget
import com.example.model.PendingCommandConfirmation
import com.google.firebase.ai.type.FunctionDeclaration
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.Schema
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

enum class CommandPermission {
    NONE,
    ACCESS_NETWORK_STATE,
    INTERNAL_APP_NAVIGATION,
    APP_PREFERENCES_WRITE,
    ACTIVE_SESSION_CONTROL
}

enum class AuthorizedCommandName(
    val functionName: String,
    val requiredPermissions: Set<CommandPermission>,
    val description: String
) {
    GET_DEVICE_DATETIME(
        functionName = "get_device_datetime",
        requiredPermissions = setOf(CommandPermission.NONE),
        description = "Consulta a data, hora local e fuso horário atuais do aparelho."
    ),
    GET_CONNECTION_STATUS(
        functionName = "get_connection_status",
        requiredPermissions = setOf(CommandPermission.ACCESS_NETWORK_STATE),
        description = "Consulta o estado real da rede Wi-Fi/Internet e da sessão Gemini Live."
    ),
    OPEN_JARVIS_SCREEN(
        functionName = "open_jarvis_screen",
        requiredPermissions = setOf(CommandPermission.INTERNAL_APP_NAVIGATION),
        description = "Abre uma tela interna permitida do próprio aplicativo Jarvis (dashboard ou settings)."
    ),
    UPDATE_JARVIS_SETTING(
        functionName = "update_jarvis_setting",
        requiredPermissions = setOf(CommandPermission.APP_PREFERENCES_WRITE),
        description = "Altera configurações do aplicativo Jarvis. Ações sensíveis de energia/boot exigem confirmação explícita do usuário."
    ),
    END_VOICE_CONVERSATION(
        functionName = "end_voice_conversation",
        requiredPermissions = setOf(CommandPermission.ACTIVE_SESSION_CONTROL),
        description = "Encerra a conversa por voz ativa com o Gemini Live e retorna para escuta local de 'Jarvis'."
    );

    companion object {
        fun fromFunctionName(name: String): AuthorizedCommandName? {
            return entries.firstOrNull { it.functionName == name }
        }
    }
}

data class ToolCallRequest(
    val callId: String?,
    val name: String,
    val args: Map<String, JsonElement>
)

data class ToolCallOutcome(
    val callId: String?,
    val functionName: String,
    val success: Boolean,
    val responseJson: JsonObject,
    val errorCode: String? = null
)

data class ConnectionStatusInfo(
    val isOnline: Boolean,
    val isValidated: Boolean,
    val transport: String,
    val geminiState: String,
    val assistantState: String
)

sealed interface SettingApplyResult {
    data class Applied(val summaryPtBr: String) : SettingApplyResult
    data class Invalid(val message: String) : SettingApplyResult
}

interface VoiceCommandBridge {
    fun hasPermission(permission: CommandPermission): Boolean
    fun readConnectionSnapshot(): ConnectionStatusInfo
    fun requestOpenScreen(screen: JarvisScreenTarget): Boolean
    suspend fun applyNonSensitiveSetting(key: String, value: String): SettingApplyResult
    suspend fun applyConfirmedSensitiveSetting(key: String, value: String): SettingApplyResult
    fun enqueueSensitiveConfirmation(confirmation: PendingCommandConfirmation)
    fun scheduleEndConversation(reason: String)
}

object VoiceCommandRegistry {
    const val KEY_PLAYBACK_VOLUME = "playback_volume"
    const val KEY_PLAYBACK_ENABLED = "playback_enabled"
    const val KEY_WAKE_SENSITIVITY = "wake_sensitivity"
    const val KEY_AUDIO_INPUT_SOURCE = "audio_input_source"
    const val KEY_KEEP_WAKELOCK = "keep_wakelock"
    const val KEY_AUTO_START_BOOT = "auto_start_boot"

    val NON_SENSITIVE_SETTING_KEYS = setOf(
        KEY_PLAYBACK_VOLUME,
        KEY_PLAYBACK_ENABLED,
        KEY_WAKE_SENSITIVITY,
        KEY_AUDIO_INPUT_SOURCE
    )

    val SENSITIVE_SETTING_KEYS = setOf(
        KEY_KEEP_WAKELOCK,
        KEY_AUTO_START_BOOT
    )

    val ALL_ALLOWED_SETTING_KEYS = NON_SENSITIVE_SETTING_KEYS + SENSITIVE_SETTING_KEYS

    @OptIn(PublicPreviewAPI::class)
    fun buildGeminiFunctionDeclarations(): List<FunctionDeclaration> {
        return listOf(
            FunctionDeclaration(
                name = AuthorizedCommandName.GET_DEVICE_DATETIME.functionName,
                description = AuthorizedCommandName.GET_DEVICE_DATETIME.description,
                parameters = mapOf(
                    "format" to Schema.enumeration(
                        values = listOf("full", "time", "date"),
                        description = "Formato desejado: full, time ou date."
                    )
                ),
                optionalParameters = listOf("format")
            ),
            FunctionDeclaration(
                name = AuthorizedCommandName.GET_CONNECTION_STATUS.functionName,
                description = AuthorizedCommandName.GET_CONNECTION_STATUS.description,
                parameters = emptyMap(),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = AuthorizedCommandName.OPEN_JARVIS_SCREEN.functionName,
                description = AuthorizedCommandName.OPEN_JARVIS_SCREEN.description,
                parameters = mapOf(
                    "screen" to Schema.enumeration(
                        values = listOf("dashboard", "settings"),
                        description = "Tela interna do Jarvis: dashboard (principal) ou settings (configurações)."
                    )
                ),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = AuthorizedCommandName.UPDATE_JARVIS_SETTING.functionName,
                description = AuthorizedCommandName.UPDATE_JARVIS_SETTING.description,
                parameters = mapOf(
                    "setting_key" to Schema.enumeration(
                        values = ALL_ALLOWED_SETTING_KEYS.sorted(),
                        description = "Configuração permitida do Jarvis."
                    ),
                    "value" to Schema.string(
                        description = "Novo valor: volume 0.0..1.0, sensibilidade 0.15..0.95, booleano true/false ou fonte VOICE_RECOGNITION/VOICE_COMMUNICATION/MIC."
                    )
                ),
                optionalParameters = emptyList()
            ),
            FunctionDeclaration(
                name = AuthorizedCommandName.END_VOICE_CONVERSATION.functionName,
                description = AuthorizedCommandName.END_VOICE_CONVERSATION.description,
                parameters = mapOf(
                    "reason" to Schema.string(
                        description = "Motivo curto do encerramento da conversa."
                    )
                ),
                optionalParameters = listOf("reason")
            )
        )
    }
}

/**
 * Executor estrito de comandos autorizados do Jarvis:
 * - Lista fechada de funções permitidas (sem controle irrestrito do Android).
 * - Validação rigorosa de parâmetros e permissões antes de executar qualquer ação.
 * - Ações sensíveis nunca executam diretamente sem confirmação explícita do usuário.
 */
class VoiceCommandExecutor(
    private val bridge: VoiceCommandBridge,
    private val nowMillisProvider: () -> Long = System::currentTimeMillis
) {
    companion object {
        private const val TAG = "VoiceCommandExecutor"
        private val PT_BR_LOCALE = Locale("pt", "BR")
    }

    suspend fun execute(request: ToolCallRequest): ToolCallOutcome {
        val spec = AuthorizedCommandName.fromFunctionName(request.name)
            ?: return reject(
                request = request,
                code = "UNAUTHORIZED_COMMAND",
                message = "Função '${request.name}' não é autorizada pela política do Jarvis."
            )

        for (perm in spec.requiredPermissions) {
            if (perm != CommandPermission.NONE && !bridge.hasPermission(perm)) {
                return reject(
                    request = request,
                    code = "PERMISSION_DENIED",
                    message = "Permissão necessária '${perm.name}' não concedida para '${spec.functionName}'."
                )
            }
        }

        return try {
            when (spec) {
                AuthorizedCommandName.GET_DEVICE_DATETIME -> executeGetDateTime(request)
                AuthorizedCommandName.GET_CONNECTION_STATUS -> executeGetConnectionStatus(request)
                AuthorizedCommandName.OPEN_JARVIS_SCREEN -> executeOpenScreen(request)
                AuthorizedCommandName.UPDATE_JARVIS_SETTING -> executeUpdateSetting(request)
                AuthorizedCommandName.END_VOICE_CONVERSATION -> executeEndConversation(request)
            }
        } catch (e: SecurityException) {
            JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, "Violação de segurança em '${spec.functionName}'", e)
            reject(request, "PERMISSION_DENIED", e.localizedMessage ?: "Permissão negada pelo sistema.")
        } catch (e: Exception) {
            JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, "Falha ao executar '${spec.functionName}'", e)
            reject(request, "EXECUTION_FAILED", e.localizedMessage ?: "Falha inesperada na execução local.")
        }
    }

    private fun executeGetDateTime(request: ToolCallRequest): ToolCallOutcome {
        val allowedKeys = setOf("format")
        val unknown = request.args.keys - allowedKeys
        if (unknown.isNotEmpty()) {
            return reject(request, "INVALID_ARGUMENTS", "Parâmetros não suportados: ${unknown.joinToString()}")
        }

        val format = extractStringArg(request.args["format"])?.lowercase() ?: "full"
        if (format !in setOf("full", "time", "date")) {
            return reject(request, "INVALID_ARGUMENTS", "Parâmetro 'format' inválido: '$format'. Use full, time ou date.")
        }

        val now = Date(nowMillisProvider())
        val dateStr = SimpleDateFormat("dd/MM/yyyy", PT_BR_LOCALE).format(now)
        val timeStr = SimpleDateFormat("HH:mm", PT_BR_LOCALE).format(now)
        val dayStr = SimpleDateFormat("EEEE", PT_BR_LOCALE).format(now)
        val tz = TimeZone.getDefault().id

        val response = buildJsonObject {
            put("ok", true)
            if (format == "full" || format == "date") {
                put("date", dateStr)
                put("dayOfWeek", dayStr)
            }
            if (format == "full" || format == "time") {
                put("time", timeStr)
            }
            put("timezone", tz)
        }
        JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Comando get_device_datetime ($format) executado.")
        return ToolCallOutcome(request.callId, request.name, success = true, responseJson = response)
    }

    private fun executeGetConnectionStatus(request: ToolCallRequest): ToolCallOutcome {
        if (request.args.isNotEmpty()) {
            return reject(request, "INVALID_ARGUMENTS", "get_connection_status não aceita parâmetros.")
        }
        val status = bridge.readConnectionSnapshot()
        val response = buildJsonObject {
            put("ok", true)
            put("online", status.isOnline)
            put("validated", status.isValidated)
            put("transport", status.transport)
            put("geminiState", status.geminiState)
            put("assistantState", status.assistantState)
        }
        JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Comando get_connection_status: online=${status.isOnline} (${status.transport}).")
        return ToolCallOutcome(request.callId, request.name, success = true, responseJson = response)
    }

    private fun executeOpenScreen(request: ToolCallRequest): ToolCallOutcome {
        val allowedKeys = setOf("screen")
        val unknown = request.args.keys - allowedKeys
        if (unknown.isNotEmpty()) {
            return reject(request, "INVALID_ARGUMENTS", "Parâmetros não suportados: ${unknown.joinToString()}")
        }

        val screenArg = extractStringArg(request.args["screen"])?.lowercase()
            ?: return reject(request, "INVALID_ARGUMENTS", "Parâmetro obrigatório 'screen' ausente.")

        val target = when (screenArg) {
            "dashboard" -> JarvisScreenTarget.DASHBOARD
            "settings" -> JarvisScreenTarget.SETTINGS
            else -> return reject(
                request,
                "INVALID_ARGUMENTS",
                "Tela '$screenArg' não permitida. Somente 'dashboard' ou 'settings' do Jarvis."
            )
        }

        val navigated = bridge.requestOpenScreen(target)
        if (!navigated) {
            return reject(request, "EXECUTION_FAILED", "Não foi possível solicitar abertura da tela '$screenArg'.")
        }

        JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Comando open_jarvis_screen -> $target.")
        val response = buildJsonObject {
            put("ok", true)
            put("openedScreen", screenArg)
        }
        return ToolCallOutcome(request.callId, request.name, success = true, responseJson = response)
    }

    private suspend fun executeUpdateSetting(request: ToolCallRequest): ToolCallOutcome {
        val allowedKeys = setOf("setting_key", "value")
        val unknown = request.args.keys - allowedKeys
        if (unknown.isNotEmpty()) {
            return reject(request, "INVALID_ARGUMENTS", "Parâmetros não suportados: ${unknown.joinToString()}")
        }

        val settingKey = extractStringArg(request.args["setting_key"])?.lowercase()
            ?: return reject(request, "INVALID_ARGUMENTS", "Parâmetro obrigatório 'setting_key' ausente.")

        if (settingKey !in VoiceCommandRegistry.ALL_ALLOWED_SETTING_KEYS) {
            return reject(
                request,
                "UNAUTHORIZED_SETTING",
                "Configuração '$settingKey' não é permitida."
            )
        }

        val rawValue = extractScalarArg(request.args["value"])
            ?: return reject(request, "INVALID_ARGUMENTS", "Parâmetro obrigatório 'value' ausente.")

        val validationError = validateSettingValue(settingKey, rawValue)
        if (validationError != null) {
            return reject(request, "INVALID_ARGUMENTS", validationError)
        }

        // Ações sensíveis exigem confirmação explícita do usuário (botão na tela ou fala "confirmar").
        if (settingKey in VoiceCommandRegistry.SENSITIVE_SETTING_KEYS) {
            val confirmationId = request.callId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
            val summary = buildSensitiveConfirmationSummary(settingKey, rawValue)
            bridge.enqueueSensitiveConfirmation(
                PendingCommandConfirmation(
                    id = confirmationId,
                    commandName = request.name,
                    summaryPtBr = summary,
                    settingKey = settingKey,
                    rawValue = rawValue
                )
            )
            JarvisDiagnostics.log(
                DiagnosticLevel.WARN,
                TAG,
                "Ação sensível '$settingKey=$rawValue' aguarda confirmação explícita do usuário."
            )
            val response = buildJsonObject {
                put("ok", false)
                put("requiresConfirmation", true)
                put("confirmationId", confirmationId)
                put("actionSummary", summary)
                put("message", "Confirmação explícita necessária: peça ao usuário para confirmar na tela ou dizer 'confirmar'.")
            }
            return ToolCallOutcome(
                callId = request.callId,
                functionName = request.name,
                success = false,
                responseJson = response,
                errorCode = "CONFIRMATION_REQUIRED"
            )
        }

        return when (val result = bridge.applyNonSensitiveSetting(settingKey, rawValue)) {
            is SettingApplyResult.Applied -> {
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Configuração aplicada: ${result.summaryPtBr}")
                val response = buildJsonObject {
                    put("ok", true)
                    put("settingKey", settingKey)
                    put("appliedValue", rawValue)
                    put("summary", result.summaryPtBr)
                }
                ToolCallOutcome(request.callId, request.name, success = true, responseJson = response)
            }

            is SettingApplyResult.Invalid -> {
                reject(request, "INVALID_ARGUMENTS", result.message)
            }
        }
    }

    private fun executeEndConversation(request: ToolCallRequest): ToolCallOutcome {
        val allowedKeys = setOf("reason")
        val unknown = request.args.keys - allowedKeys
        if (unknown.isNotEmpty()) {
            return reject(request, "INVALID_ARGUMENTS", "Parâmetros não suportados: ${unknown.joinToString()}")
        }

        val reason = (extractStringArg(request.args["reason"]) ?: "Encerramento solicitado pelo usuário")
            .take(120)

        bridge.scheduleEndConversation(reason)
        JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Comando end_voice_conversation autorizado: $reason")
        val response = buildJsonObject {
            put("ok", true)
            put("status", "closing")
            put("reason", reason)
        }
        return ToolCallOutcome(request.callId, request.name, success = true, responseJson = response)
    }

    private fun validateSettingValue(settingKey: String, rawValue: String): String? {
        return when (settingKey) {
            VoiceCommandRegistry.KEY_PLAYBACK_VOLUME -> {
                val vol = rawValue.toFloatOrNull()
                    ?: return "Volume inválido: '$rawValue'. Informe um número entre 0.0 e 1.0."
                if (vol.isNaN() || vol < 0f || vol > 1f) {
                    "Volume fora da faixa permitida (0.0 a 1.0): $vol."
                } else {
                    null
                }
            }

            VoiceCommandRegistry.KEY_WAKE_SENSITIVITY -> {
                val sens = rawValue.toFloatOrNull()
                    ?: return "Sensibilidade inválida: '$rawValue'. Informe entre 0.15 e 0.95."
                if (sens.isNaN() || sens < 0.15f || sens > 0.95f) {
                    "Sensibilidade fora da faixa permitida (0.15 a 0.95): $sens."
                } else {
                    null
                }
            }

            VoiceCommandRegistry.KEY_PLAYBACK_ENABLED,
            VoiceCommandRegistry.KEY_KEEP_WAKELOCK,
            VoiceCommandRegistry.KEY_AUTO_START_BOOT -> {
                if (rawValue.lowercase() !in setOf("true", "false")) {
                    "Valor booleano inválido para '$settingKey': '$rawValue'. Use true ou false."
                } else {
                    null
                }
            }

            VoiceCommandRegistry.KEY_AUDIO_INPUT_SOURCE -> {
                val upper = rawValue.uppercase()
                if (AudioInputSourcePreference.entries.none { it.name == upper }) {
                    "Fonte de áudio inválida: '$rawValue'."
                } else {
                    null
                }
            }

            else -> "Configuração desconhecida: '$settingKey'."
        }
    }

    private fun buildSensitiveConfirmationSummary(settingKey: String, rawValue: String): String {
        val enabled = rawValue.equals("true", ignoreCase = true)
        return when (settingKey) {
            VoiceCommandRegistry.KEY_KEEP_WAKELOCK -> if (enabled) {
                "Ativar retenção de CPU com tela apagada (maior consumo de energia)"
            } else {
                "Desativar retenção de CPU com tela apagada (pode pausar escuta em standby)"
            }

            VoiceCommandRegistry.KEY_AUTO_START_BOOT -> if (enabled) {
                "Ativar inicialização automática após reiniciar o aparelho"
            } else {
                "Desativar inicialização automática após reiniciar o aparelho"
            }

            else -> "Alterar configuração sensível $settingKey para $rawValue"
        }
    }

    private fun extractStringArg(element: JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        return primitive.content.trim().takeIf { it.isNotEmpty() }
    }

    private fun extractScalarArg(element: JsonElement?): String? {
        val primitive = element as? JsonPrimitive ?: return null
        primitive.booleanOrNull?.let { return it.toString() }
        primitive.floatOrNull?.let { return it.toString() }
        return primitive.content.trim().takeIf { it.isNotEmpty() }
    }

    private fun reject(request: ToolCallRequest, code: String, message: String): ToolCallOutcome {
        JarvisDiagnostics.log(DiagnosticLevel.WARN, TAG, "Comando '${request.name}' rejeitado ($code): $message")
        val response = buildJsonObject {
            put("ok", false)
            put("error", code)
            put("message", message)
        }
        return ToolCallOutcome(
            callId = request.callId,
            functionName = request.name,
            success = false,
            responseJson = response,
            errorCode = code
        )
    }
}
