package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Responsável exclusivamente pela reprodução de áudio em PCM 16-bit, 24 kHz, mono, little-endian.
 * Inclui controle de volume dinâmico, AudioFocus transitório e parada imediata em barge-in.
 */
class AudioPlaybackManager(context: Context? = null) {

    companion object {
        private const val TAG = "AudioPlayback"
        const val SAMPLE_RATE_24K = 24_000
        private const val MAX_QUEUED_CHUNKS = 48
    }

    private val appContext = context?.applicationContext
    private val audioManager: AudioManager? =
        appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var audioTrack: AudioTrack? = null
    private var chunkChannel: Channel<ByteArray>? = null
    private var playbackJob: Job? = null
    private var currentVolume: Float = 0.85f
    private var focusRequest: AudioFocusRequest? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Foco de áudio perdido; pausando reprodução.")
                stop()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                synchronized(lock) {
                    try {
                        audioTrack?.setVolume((currentVolume * 0.35f).coerceIn(0f, 1f))
                    } catch (_: Exception) {
                    }
                }
            }

            AudioManager.AUDIOFOCUS_GAIN,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> {
                synchronized(lock) {
                    try {
                        audioTrack?.setVolume(currentVolume)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        synchronized(lock) {
            currentVolume = clamped
            try {
                audioTrack?.setVolume(clamped)
            } catch (_: Exception) {
            }
        }
    }

    fun getVolume(): Float = synchronized(lock) { currentVolume }

    fun enqueue24k(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return

        val channel = synchronized(lock) {
            if (chunkChannel == null || playbackJob?.isActive != true) {
                val created = Channel<ByteArray>(capacity = MAX_QUEUED_CHUNKS)
                chunkChannel = created
                playbackJob = scope.launch {
                    consumeQueue(created)
                }
                created
            } else {
                chunkChannel!!
            }
        }
        channel.trySend(pcmBytes)
    }

    private suspend fun consumeQueue(channel: Channel<ByteArray>) {
        try {
            for (chunk in channel) {
                if (!currentCoroutineContext().isActive) break
                writeChunkSync(chunk)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            JarvisDiagnostics.log(DiagnosticLevel.ERROR, TAG, "Erro na fila de reprodução 24 kHz", e)
            synchronized(lock) {
                releaseLocked()
            }
        }
    }

    private suspend fun writeChunkSync(pcmBytes: ByteArray) {
        val track = synchronized(lock) {
            audioTrack ?: createAudioTrack()?.also {
                audioTrack = it
                requestAudioFocusLocked()
                it.setVolume(currentVolume)
                it.play()
            }
        } ?: return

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
            playbackJob?.cancel()
            playbackJob = null
            chunkChannel?.close()
            chunkChannel = null
            releaseLocked()
        }
    }

    private fun requestAudioFocusLocked() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(focusChangeListener)
                    .build()
                    .also { focusRequest = it }
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    focusChangeListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
        } catch (_: Exception) {
        }
    }

    private fun abandonAudioFocusLocked() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(focusChangeListener)
            }
        } catch (_: Exception) {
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
        abandonAudioFocusLocked()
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
