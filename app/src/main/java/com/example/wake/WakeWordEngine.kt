package com.example.wake

import android.content.Context
import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.Locale
import kotlin.math.abs

data class KwsSensitivityParams(
    val score: Float,
    val threshold: Float
)

interface WakeWordEngine {
    val isModelBundled: Boolean
    val isEngineReady: Boolean
    fun processPcm16kFrame(
        pcm16Le: ByteArray,
        bytesRead: Int,
        normalizedRms: Float,
        sensitivity: Float
    ): Boolean

    fun reset()
    fun release()
}

/**
 * Detector local da palavra "Jarvis" baseado em Sherpa-ONNX (Zipformer KWS int8, ~5 MB).
 * Configurado com 2 threads, provider CPU e buffer reutilizável sem alocações por frame
 * para compatibilidade com ARM32 (armeabi-v7a) e ~1 GB de RAM na Echo Show 5 Gen 2.
 */
class SherpaCompatibleWakeEngine(context: Context) : WakeWordEngine {

    companion object {
        private const val TAG = "SherpaWakeEngine"
        private const val ASSETS_KWS_DIR = "sherpa-onnx-kws"
        private const val ENCODER_ASSET = "$ASSETS_KWS_DIR/encoder.int8.onnx"
        private const val DECODER_ASSET = "$ASSETS_KWS_DIR/decoder.int8.onnx"
        private const val JOINER_ASSET = "$ASSETS_KWS_DIR/joiner.int8.onnx"
        private const val TOKENS_ASSET = "$ASSETS_KWS_DIR/tokens.txt"
        private const val KEYWORDS_ASSET = "$ASSETS_KWS_DIR/keywords.txt"
        private const val JARVIS_BPE_TOKENS = "▁JA R VI S"
        private const val SAMPLE_RATE = 16_000
        private const val NUM_THREADS = 2
        private const val COOLDOWN_MS = 2500L

        fun mapSensitivityToKwsParams(sensitivity: Float): KwsSensitivityParams {
            val clamped = sensitivity.coerceIn(0.15f, 0.95f)
            // Sensibilidade maior -> threshold menor e score maior
            val normalized = (clamped - 0.15f) / 0.80f
            val threshold = (0.55f - normalized * 0.40f).coerceIn(0.15f, 0.55f)
            val score = (1.0f + normalized * 0.80f).coerceIn(1.0f, 1.8f)
            return KwsSensitivityParams(score = score, threshold = threshold)
        }

        fun buildDynamicKeywordSpec(sensitivity: Float): String {
            val params = mapSensitivityToKwsParams(sensitivity)
            return String.format(
                Locale.US,
                "%s :%.2f #%.2f @JARVIS",
                JARVIS_BPE_TOKENS,
                params.score,
                params.threshold
            )
        }

        fun convertPcm16LeToFloat(
            pcm16Le: ByteArray,
            bytesRead: Int,
            outFloats: FloatArray
        ): Int {
            val sampleCount = (bytesRead / 2).coerceAtMost(outFloats.size)
            for (i in 0 until sampleCount) {
                val low = pcm16Le[i * 2].toInt() and 0xFF
                val high = pcm16Le[i * 2 + 1].toInt()
                val sample = ((high shl 8) or low).toShort().toInt()
                outFloats[i] = sample / 32768.0f
            }
            return sampleCount
        }
    }

    private val appContext = context.applicationContext
    private val lock = Any()

    override val isModelBundled: Boolean = checkKwsAssetsPresent()

    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null
    private var floatScratch = FloatArray(512)
    private var activeSensitivity = -1f
    private var lastTriggerMs = 0L
    private var initializationFailed = false

    override val isEngineReady: Boolean
        get() = synchronized(lock) { spotter != null && stream != null }

    private fun checkKwsAssetsPresent(): Boolean {
        return try {
            val files = appContext.assets.list(ASSETS_KWS_DIR)?.toSet().orEmpty()
            val ready = "encoder.int8.onnx" in files &&
                "decoder.int8.onnx" in files &&
                "joiner.int8.onnx" in files &&
                "tokens.txt" in files &&
                "keywords.txt" in files
            JarvisDiagnostics.log(
                DiagnosticLevel.INFO,
                TAG,
                "Modelos Sherpa-ONNX int8 em assets: $ready (arquivos=${files.size})"
            )
            ready
        } catch (e: Exception) {
            JarvisDiagnostics.log(DiagnosticLevel.WARN, TAG, "Falha ao inspecionar assets KWS", e)
            false
        }
    }

    private fun ensureInitializedLocked(sensitivity: Float): Boolean {
        if (initializationFailed || !isModelBundled) return false

        if (spotter == null) {
            try {
                val params = mapSensitivityToKwsParams(sensitivity)
                val config = KeywordSpotterConfig(
                    featConfig = FeatureConfig(
                        sampleRate = SAMPLE_RATE,
                        featureDim = 80
                    ),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = ENCODER_ASSET,
                            decoder = DECODER_ASSET,
                            joiner = JOINER_ASSET
                        ),
                        tokens = TOKENS_ASSET,
                        numThreads = NUM_THREADS,
                        debug = false,
                        provider = "cpu"
                    ),
                    maxActivePaths = 4,
                    keywordsFile = KEYWORDS_ASSET,
                    keywordsScore = params.score,
                    keywordsThreshold = params.threshold,
                    numTrailingBlanks = 1
                )

                val createdSpotter = KeywordSpotter(
                    assetManager = appContext.assets,
                    config = config
                )
                val keywordSpec = buildDynamicKeywordSpec(sensitivity)
                val createdStream = createdSpotter.createStream(keywordSpec)
                spotter = createdSpotter
                stream = createdStream
                activeSensitivity = sensitivity
                JarvisDiagnostics.log(
                    DiagnosticLevel.INFO,
                    TAG,
                    "Sherpa-ONNX KeywordSpotter inicializado (threads=$NUM_THREADS, spec='$keywordSpec')."
                )
            } catch (t: Throwable) {
                initializationFailed = true
                releaseLocked()
                JarvisDiagnostics.log(
                    DiagnosticLevel.ERROR,
                    TAG,
                    "Falha ao carregar Sherpa-ONNX nativo (${t.javaClass.simpleName}): ${t.message}"
                )
                return false
            }
        } else if (abs(sensitivity - activeSensitivity) >= 0.03f) {
            // Atualiza o stream com o novo limiar sem recarregar o modelo ONNX.
            try {
                stream?.release()
                val keywordSpec = buildDynamicKeywordSpec(sensitivity)
                stream = spotter?.createStream(keywordSpec)
                activeSensitivity = sensitivity
                JarvisDiagnostics.log(
                    DiagnosticLevel.INFO,
                    TAG,
                    "Sensibilidade KWS atualizada para '$keywordSpec'."
                )
            } catch (t: Throwable) {
                JarvisDiagnostics.log(
                    DiagnosticLevel.WARN,
                    TAG,
                    "Erro ao reconfigurar stream KWS: ${t.message}"
                )
            }
        }

        return spotter != null && stream != null
    }

    override fun processPcm16kFrame(
        pcm16Le: ByteArray,
        bytesRead: Int,
        normalizedRms: Float,
        sensitivity: Float
    ): Boolean {
        if (bytesRead < 2) return false

        synchronized(lock) {
            if (!ensureInitializedLocked(sensitivity)) {
                return false
            }

            val currentSpotter = spotter ?: return false
            val currentStream = stream ?: return false

            val neededFloats = bytesRead / 2
            if (floatScratch.size < neededFloats) {
                floatScratch = FloatArray(neededFloats)
            }

            val count = convertPcm16LeToFloat(pcm16Le, bytesRead, floatScratch)
            val samples = if (count == floatScratch.size) floatScratch else floatScratch.copyOf(count)
            currentStream.acceptWaveform(samples, SAMPLE_RATE)

            var detectedKeyword = ""
            while (currentSpotter.isReady(currentStream)) {
                currentSpotter.decode(currentStream)
                val result = currentSpotter.getResult(currentStream)
                if (result.keyword.isNotEmpty()) {
                    detectedKeyword = result.keyword
                    currentSpotter.reset(currentStream)
                    break
                }
            }

            if (detectedKeyword.isNotEmpty()) {
                val now = System.currentTimeMillis()
                if (now - lastTriggerMs < COOLDOWN_MS) {
                    JarvisDiagnostics.log(
                        DiagnosticLevel.INFO,
                        TAG,
                        "Disparo repetido ignorado pelo cooldown ($detectedKeyword)."
                    )
                    return false
                }
                lastTriggerMs = now
                JarvisDiagnostics.log(
                    DiagnosticLevel.INFO,
                    TAG,
                    "Wake word detectada localmente: '$detectedKeyword' (RMS=${"%.2f".format(normalizedRms)})."
                )
                return true
            }
            return false
        }
    }

    override fun reset() {
        synchronized(lock) {
            val s = spotter
            val st = stream
            if (s != null && st != null) {
                try {
                    s.reset(st)
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun release() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        try {
            stream?.release()
        } catch (_: Throwable) {
        } finally {
            stream = null
        }
        try {
            spotter?.release()
        } catch (_: Throwable) {
        } finally {
            spotter = null
        }
    }
}
