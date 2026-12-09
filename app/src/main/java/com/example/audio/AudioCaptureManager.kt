package com.example.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import com.example.model.AudioInputSourcePreference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

interface AudioCapturePort {
    val isCapturing: Boolean

    suspend fun runCaptureLoop(
        sourcePreference: AudioInputSourcePreference,
        enableAec: Boolean = false,
        onFrame: suspend (pcm16Le: ByteArray, bytesRead: Int, normalizedRms: Float) -> Unit,
        onError: (String) -> Unit
    )

    fun release()
}

/**
 * Responsável exclusivamente pela captura única de microfone em PCM 16-bit, 16 kHz, little-endian.
 * Usa Mutex + trava atômica para garantir matematicamente que nunca existam duas capturas
 * de AudioRecord abertas simultaneamente.
 */
class AudioCaptureManager : AudioCapturePort {

    companion object {
        private const val TAG = "AudioCapture"
        const val SAMPLE_RATE_16K = 16_000
        private const val FRAME_BYTES_16K = 1024 // 512 amostras = 32 ms
    }

    private val captureMutex = Mutex()
    private val hardwareLock = Any()
    private val capturingFlag = AtomicBoolean(false)
    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null

    override val isCapturing: Boolean
        get() = capturingFlag.get()

    @SuppressLint("MissingPermission")
    override suspend fun runCaptureLoop(
        sourcePreference: AudioInputSourcePreference,
        enableAec: Boolean,
        onFrame: suspend (pcm16Le: ByteArray, bytesRead: Int, normalizedRms: Float) -> Unit,
        onError: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        captureMutex.withLock {
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_16K,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(FRAME_BYTES_16K * 4)

            val primarySource = when (sourcePreference) {
                AudioInputSourcePreference.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
                AudioInputSourcePreference.VOICE_COMMUNICATION -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
                AudioInputSourcePreference.MIC -> MediaRecorder.AudioSource.MIC
            }

            val record = createAudioRecord(primarySource, minBuffer)
                ?: if (primarySource != MediaRecorder.AudioSource.MIC) {
                    createAudioRecord(MediaRecorder.AudioSource.MIC, minBuffer)
                } else {
                    null
                }

            if (record == null) {
                val msg = "Não foi possível inicializar AudioRecord em 16 kHz PCM."
                JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, msg)
                onError(msg)
                return@withContext
            }

            synchronized(hardwareLock) {
                releaseLocked()
                audioRecord = record
                if (enableAec) {
                    echoCanceler = attachAec(record.audioSessionId)
                }
            }

            val frameBuffer = ByteArray(FRAME_BYTES_16K)

            try {
                record.startRecording()
                if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    val msg = "Microfone falhou ao iniciar captura."
                    JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, msg)
                    onError(msg)
                    return@withContext
                }

                capturingFlag.set(true)
                JarvisDiagnostics.log(
                    DiagnosticLevel.INFO,
                    TAG,
                    "Captura única 16 kHz iniciada (source=$sourcePreference)."
                )

                while (currentCoroutineContext().isActive) {
                    val read = record.read(frameBuffer, 0, frameBuffer.size)
                    if (!currentCoroutineContext().isActive) break
                    if (read > 0) {
                        val rms = computeNormalizedRms(frameBuffer, read)
                        onFrame(frameBuffer, read, rms)
                    } else if (read < 0) {
                        val msg = "Erro de leitura do AudioRecord (código $read)."
                        JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, msg)
                        onError(msg)
                        break
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, "Permissão de microfone revogada", e)
                onError("Permissão de microfone negada ou revogada.")
            } catch (e: Exception) {
                JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, "Falha na captura de áudio", e)
                onError(e.localizedMessage ?: "Erro inesperado no microfone.")
            } finally {
                capturingFlag.set(false)
                synchronized(hardwareLock) {
                    releaseLocked()
                }
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Microfone liberado com segurança.")
            }
        }
    }

    override fun release() {
        capturingFlag.set(false)
        synchronized(hardwareLock) {
            releaseLocked()
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(source: Int, bufferSize: Int): AudioRecord? {
        return try {
            val candidate = AudioRecord(
                source,
                SAMPLE_RATE_16K,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
            if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                candidate
            } else {
                candidate.release()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun attachAec(audioSessionId: Int): AcousticEchoCanceler? {
        return try {
            if (!AcousticEchoCanceler.isAvailable()) return null
            AcousticEchoCanceler.create(audioSessionId)?.apply {
                enabled = true
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Cancelamento de eco (AEC) ativado.")
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseLocked() {
        val aec = echoCanceler
        echoCanceler = null
        try {
            aec?.release()
        } catch (_: Exception) {
        }

        val record = audioRecord ?: return
        audioRecord = null
        try {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                record.stop()
            }
        } catch (_: Exception) {
        }
        try {
            record.release()
        } catch (_: Exception) {
        }
    }

    private fun computeNormalizedRms(buffer: ByteArray, bytesRead: Int): Float {
        if (bytesRead < 2) return 0f
        var sumSquares = 0.0
        val sampleCount = bytesRead / 2
        var i = 0
        while (i + 1 < bytesRead) {
            val low = buffer[i].toInt() and 0xFF
            val high = buffer[i + 1].toInt()
            val sample = (high shl 8) or low
            val normalized = sample / 32768.0
            sumSquares += normalized * normalized
            i += 2
        }
        val rms = sqrt(sumSquares / sampleCount.coerceAtLeast(1))
        return (rms * 3.5).toFloat().coerceIn(0f, 1f)
    }
}
