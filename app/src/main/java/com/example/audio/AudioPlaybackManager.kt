package com.example.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Responsável exclusivamente pela reprodução de áudio em PCM 16-bit, 24 kHz, mono, little-endian.
 * Reutiliza um único AudioTrack durante o turno ativo e libera imediatamente ao parar.
 */
class AudioPlaybackManager {

    companion object {
        private const val TAG = "AudioPlayback"
        const val SAMPLE_RATE_24K = 24_000
    }

    private val lock = Any()
    private var audioTrack: AudioTrack? = null

    suspend fun writeStreamChunk24k(pcmBytes: ByteArray) = withContext(Dispatchers.IO) {
        if (pcmBytes.isEmpty()) return@withContext

        val track = synchronized(lock) {
            audioTrack ?: createAudioTrack()?.also {
                audioTrack = it
                it.play()
            }
        } ?: return@withContext

        try {
            var offset = 0
            while (offset < pcmBytes.size && currentCoroutineContext().isActive) {
                val written = track.write(pcmBytes, offset, pcmBytes.size - offset)
                if (written <= 0) break
                offset += written
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, "Erro ao escrever PCM 24 kHz", e)
            synchronized(lock) {
                releaseLocked()
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun createAudioTrack(): AudioTrack? {
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE_24K,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(8192)

        return try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE_24K)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(minBuf)
                .build()
        } catch (e: Exception) {
            JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, "Erro ao criar AudioTrack 24 kHz", e)
            null
        }
    }

    private fun releaseLocked() {
        val track = audioTrack ?: return
        audioTrack = null
        try {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
                track.stop()
            }
        } catch (_: Exception) {
        }
        try {
            track.release()
        } catch (_: Exception) {
        }
    }
}
