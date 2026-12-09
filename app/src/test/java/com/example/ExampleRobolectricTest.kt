package com.example

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.ai.AiRepository
import com.example.ai.LiveSessionEvent
import com.example.ai.PlaceholderGeminiLiveRepository
import com.example.audio.AudioCaptureManager
import com.example.commands.LocalCommandResult
import com.example.commands.LocalCommandRouter
import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import com.example.service.BootReceiver
import com.example.service.JarvisCoordinator
import com.example.service.WakeService
import com.example.wake.SherpaCompatibleWakeEngine
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ExampleRobolectricTest {

    @Test
    fun `read app name from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Jarvis", appName)
    }

    @Test
    fun `sherpa kws int8 model assets and jarvis keywords are bundled`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val files = context.assets.list("sherpa-onnx-kws")?.toSet().orEmpty()
        assertTrue(files.contains("encoder.int8.onnx"))
        assertTrue(files.contains("decoder.int8.onnx"))
        assertTrue(files.contains("joiner.int8.onnx"))
        assertTrue(files.contains("tokens.txt"))
        assertTrue(files.contains("keywords.txt"))

        val engine = SherpaCompatibleWakeEngine(context)
        assertTrue(engine.isModelBundled)
    }

    @Test
    fun `audio capture manager starts idle and releases cleanly`() {
        val capture = AudioCaptureManager()
        assertFalse(capture.isCapturing)
        capture.release()
        assertFalse(capture.isCapturing)
    }

    @Test
    fun `boot receiver handles Android 11 boot completed safely without mic permission`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val receiver = BootReceiver()
        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
    }

    @Test
    fun `wake service refuses foreground start when RECORD_AUDIO permission is missing`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)

        val controller = Robolectric.buildService(WakeService::class.java)
        val service = controller.create().get()
        service.onStartCommand(Intent(app, WakeService::class.java).setAction(WakeService.ACTION_START), 0, 1)

        val shadowService = Shadows.shadowOf(service)
        assertNull(shadowService.lastForegroundNotification)
        assertTrue(shadowService.isStoppedBySelf)
        controller.destroy()
    }

    @Test
    fun `wake service promotes to foreground on Android 11 with RECORD_AUDIO and stops cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)

        val controller = Robolectric.buildService(WakeService::class.java)
        val service = controller.create().get()
        service.onStartCommand(Intent(app, WakeService::class.java).setAction(WakeService.ACTION_START), 0, 1)

        val shadowService = Shadows.shadowOf(service)
        assertNotNull(shadowService.lastForegroundNotification)
        assertEquals(WakeService.NOTIFICATION_ID, shadowService.lastForegroundNotificationId)

        val nm = app.getSystemService(NotificationManager::class.java)
        assertNotNull(nm.getNotificationChannel(WakeService.CHANNEL_ID))

        // Simula evento de tela apagada e verifica registro diagnóstico sem falha
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF).setPackage(app.packageName))

        // Encerra o serviço via ACTION_STOP e valida liberação de recursos
        service.onStartCommand(Intent(app, WakeService::class.java).setAction(WakeService.ACTION_STOP), 0, 2)
        assertTrue(shadowService.isStoppedBySelf)
        assertFalse(JarvisCoordinator.getInstance(app).snapshot.value.isServiceRunning)
        controller.destroy()
    }

    @Test
    fun `sherpa sensitivity mapping and pcm16 conversion behave accurately`() {
        val lowSens = SherpaCompatibleWakeEngine.mapSensitivityToKwsParams(0.15f)
        val highSens = SherpaCompatibleWakeEngine.mapSensitivityToKwsParams(0.95f)
        assertTrue(lowSens.threshold > highSens.threshold)
        assertTrue(highSens.score > lowSens.score)

        val spec = SherpaCompatibleWakeEngine.buildDynamicKeywordSpec(0.55f)
        assertTrue(spec.contains("@JARVIS"))
        assertTrue(spec.contains("▁JA R VI S"))

        val pcm = byteArrayOf(0x00, 0x00, 0xFF.toByte(), 0x7F, 0x00, 0x80.toByte())
        val floats = FloatArray(3)
        val count = SherpaCompatibleWakeEngine.convertPcm16LeToFloat(pcm, pcm.size, floats)
        assertEquals(3, count)
        assertEquals(0f, floats[0], 0.0001f)
        assertTrue(floats[1] > 0.999f)
        assertEquals(-1.0f, floats[2], 0.0001f)
    }

    @Test
    fun `placeholder live repository emits connected and pt-BR sample response`() = runTest {
        val repo = PlaceholderGeminiLiveRepository()
        val events = mutableListOf<LiveSessionEvent>()
        val collector = launch {
            repo.events.take(4).toList(events)
        }
        repo.connect(AiRepository.JARVIS_SYSTEM_INSTRUCTION_PT_BR)
        collector.join()

        assertTrue(events.any { it is LiveSessionEvent.Connected })
        assertTrue(events.any { it is LiveSessionEvent.AudioOutput24k })
        assertTrue(
            events.filterIsInstance<LiveSessionEvent.Transcript>()
                .any { it.isPlaceholder && it.text.contains("pt-BR") }
        )
    }

    @Test
    fun `local command router handles end conversation and mute commands`() {
        val router = LocalCommandRouter()
        val stopResult = router.tryHandle("Encerrar conversa")
        assertTrue(stopResult is LocalCommandResult.Handled && stopResult.shouldEndConversation)

        val muteResult = router.tryHandle("silenciar áudio")
        assertTrue(muteResult is LocalCommandResult.Handled && muteResult.togglePlaybackMute == false)

        val passThrough = router.tryHandle("Qual a previsão do tempo hoje?")
        assertEquals(LocalCommandResult.NotHandled, passThrough)
    }

    @Test
    fun `diagnostics ring buffer stays bounded at max 40 entries`() {
        repeat(55) { idx ->
            JarvisDiagnostics.log(DiagnosticLevel.INFO, "Test", "msg $idx")
        }
        assertTrue(JarvisDiagnostics.recentLogs().size <= 40)
    }

    @Test
    fun `firebase gemini live repository uses active gemini-4-live and classifies 403 app check errors`() {
        assertEquals("gemini-4-live", com.example.ai.FirebaseGeminiLiveRepository.PRIMARY_LIVE_MODEL)
        assertEquals("gemini-3.8-live", com.example.ai.FirebaseGeminiLiveRepository.FALLBACK_LIVE_MODEL)
        assertTrue(com.example.ai.FirebaseGeminiLiveRepository.isNonRetryableAuthOrClientError("HTTP 403 App Check token missing"))
        assertFalse(com.example.ai.FirebaseGeminiLiveRepository.isNonRetryableAuthOrClientError("HTTP 503 Service Unavailable"))
    }

    @Test
    fun `coordinator connects gemini live only on demand after wake and disconnects cleanly`() = kotlinx.coroutines.runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)

        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val network = cm.activeNetwork
        if (network != null) {
            val caps = Shadows.shadowOf(cm.getNetworkCapabilities(network))
            caps.addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            caps.addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        val fakeRepo = object : AiRepository {
            override val isPlaceholderMode: Boolean = false
            private val _events = kotlinx.coroutines.flow.MutableSharedFlow<LiveSessionEvent>(extraBufferCapacity = 16)
            override val events: kotlinx.coroutines.flow.Flow<LiveSessionEvent> = _events
            var connectCount = 0
            var disconnectCount = 0
            var lastInstruction: String? = null
            val sentTexts = mutableListOf<String>()

            override suspend fun connect(systemInstruction: String) {
                connectCount++
                lastInstruction = systemInstruction
                _events.emit(LiveSessionEvent.Connected)
            }

            override suspend fun sendAudioChunk16k(pcm16Le: ByteArray, bytesRead: Int) = Unit

            override suspend fun sendTextTurn(text: String) {
                sentTexts.add(text)
                _events.emit(LiveSessionEvent.Transcript(isUser = true, text = text))
                _events.emit(LiveSessionEvent.TurnComplete)
            }

            override suspend fun endUserSpeechTurn() = Unit

            override suspend fun interruptTurn() {
                _events.emit(LiveSessionEvent.Interrupted)
            }

            override suspend fun disconnect() {
                disconnectCount++
                _events.emit(LiveSessionEvent.Disconnected)
            }

            suspend fun emitError(msg: String) {
                _events.emit(LiveSessionEvent.Error(msg))
            }

            suspend fun emitAudioReply() {
                _events.emit(LiveSessionEvent.AudioOutput24k(ByteArray(960)))
            }

            suspend fun emitSpokenUserStop() {
                _events.emit(LiveSessionEvent.Transcript(isUser = true, text = "Tchau, Jarvis!"))
            }
        }

        fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            val mainLooper = Shadows.shadowOf(android.os.Looper.getMainLooper())
            while (!predicate() && System.currentTimeMillis() < deadline) {
                mainLooper.idleFor(java.time.Duration.ofMillis(25))
                Thread.sleep(5)
            }
            mainLooper.idle()
            assertTrue("Timeout aguardando condição do coordenador", predicate())
        }

        val coordinator = JarvisCoordinator.createForTest(app, fakeRepo)
        coordinator.onServiceStarted()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        // Sem palavra de ativação, o Gemini Live NÃO deve abrir conexão permanente.
        assertEquals(0, fakeRepo.connectCount)
        assertEquals(com.example.model.GeminiConnectionState.DISCONNECTED, coordinator.snapshot.value.geminiState)

        // Após acionar a palavra "Jarvis", conecta sob demanda com instrução pt-BR.
        coordinator.triggerWakeWordManually()
        waitUntil {
            fakeRepo.connectCount == 1 &&
                coordinator.snapshot.value.geminiState == com.example.model.GeminiConnectionState.CONNECTED
        }

        assertEquals(1, fakeRepo.connectCount)
        assertTrue(fakeRepo.lastInstruction.orEmpty().contains("português brasileiro"))
        assertEquals(com.example.model.GeminiConnectionState.CONNECTED, coordinator.snapshot.value.geminiState)

        // Simula resposta em áudio 24 kHz e valida interrupção explícita pelo usuário.
        fakeRepo.emitAudioReply()
        waitUntil { coordinator.snapshot.value.state == com.example.model.AssistantState.RESPONDING }
        coordinator.interruptResponse()
        waitUntil { coordinator.snapshot.value.state == com.example.model.AssistantState.LISTENING }

        // Envia texto e valida encerramento por comando falado transcrito.
        coordinator.sendTextCommand("Qual a previsão do tempo?")
        waitUntil { fakeRepo.sentTexts.contains("Qual a previsão do tempo?") }
        assertTrue(fakeRepo.sentTexts.contains("Qual a previsão do tempo?"))

        fakeRepo.emitSpokenUserStop()
        waitUntil {
            fakeRepo.disconnectCount >= 1 &&
                coordinator.snapshot.value.geminiState == com.example.model.GeminiConnectionState.DISCONNECTED
        }
        assertTrue(fakeRepo.disconnectCount >= 1)
        assertEquals(com.example.model.GeminiConnectionState.DISCONNECTED, coordinator.snapshot.value.geminiState)

        // Reconecta sob demanda e valida tratamento de erro do Gemini Live.
        coordinator.triggerWakeWordManually()
        waitUntil { coordinator.snapshot.value.geminiState == com.example.model.GeminiConnectionState.CONNECTED }
        fakeRepo.emitError("Erro simulado de rede")
        waitUntil {
            coordinator.snapshot.value.state == com.example.model.AssistantState.INTERNET_ERROR &&
                coordinator.snapshot.value.geminiState == com.example.model.GeminiConnectionState.ERROR
        }

        coordinator.onServiceStopped()
        waitUntil { !coordinator.snapshot.value.isServiceRunning }
        assertFalse(coordinator.snapshot.value.isServiceRunning)
    }

    @Test
    fun `audio playback manager clamps volume and stops cleanly`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val playback = com.example.audio.AudioPlaybackManager(app)
        playback.setVolume(1.5f)
        assertEquals(1.0f, playback.getVolume(), 0.001f)
        playback.setVolume(-0.4f)
        assertEquals(0.0f, playback.getVolume(), 0.001f)
        playback.setVolume(0.75f)
        assertEquals(0.75f, playback.getVolume(), 0.001f)

        playback.enqueue24k(ByteArray(480))
        playback.stop()
    }

    // --- Fakes e utilitários para testar todos os caminhos de sucesso e falha da integração ---

    private class FakeAudioCapturePort : com.example.audio.AudioCapturePort {
        private val capturing = java.util.concurrent.atomic.AtomicBoolean(false)
        val activeCaptureCount = java.util.concurrent.atomic.AtomicInteger(0)
        val maxConcurrentCaptures = java.util.concurrent.atomic.AtomicInteger(0)
        val startCount = java.util.concurrent.atomic.AtomicInteger(0)
        val releaseCount = java.util.concurrent.atomic.AtomicInteger(0)
        val lastEnableAec = java.util.concurrent.atomic.AtomicBoolean(false)

        private var onFrameCallback: (suspend (ByteArray, Int, Float) -> Unit)? = null
        private var onErrorCallback: ((String) -> Unit)? = null

        override val isCapturing: Boolean
            get() = capturing.get()

        override suspend fun runCaptureLoop(
            sourcePreference: com.example.model.AudioInputSourcePreference,
            enableAec: Boolean,
            onFrame: suspend (pcm16Le: ByteArray, bytesRead: Int, normalizedRms: Float) -> Unit,
            onError: (String) -> Unit
        ) {
            val activeNow = activeCaptureCount.incrementAndGet()
            while (true) {
                val prevMax = maxConcurrentCaptures.get()
                if (activeNow <= prevMax || maxConcurrentCaptures.compareAndSet(prevMax, activeNow)) break
            }
            capturing.set(true)
            startCount.incrementAndGet()
            lastEnableAec.set(enableAec)
            onFrameCallback = onFrame
            onErrorCallback = onError
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                capturing.set(false)
                activeCaptureCount.decrementAndGet()
            }
        }

        suspend fun emitFrame(pcm: ByteArray = ByteArray(1024), rms: Float = 0.02f) {
            onFrameCallback?.invoke(pcm, pcm.size, rms)
        }

        fun emitMicError(message: String) {
            onErrorCallback?.invoke(message)
        }

        override fun release() {
            capturing.set(false)
            releaseCount.incrementAndGet()
        }
    }

    private class FakeWakeWordEngine(
        override val isModelBundled: Boolean = true
    ) : com.example.wake.WakeWordEngine {
        val triggerNextFrame = java.util.concurrent.atomic.AtomicBoolean(false)
        val resetCount = java.util.concurrent.atomic.AtomicInteger(0)
        val releaseCount = java.util.concurrent.atomic.AtomicInteger(0)
        val processedFrameCount = java.util.concurrent.atomic.AtomicInteger(0)

        override val isEngineReady: Boolean
            get() = true

        override fun processPcm16kFrame(
            pcm16Le: ByteArray,
            bytesRead: Int,
            normalizedRms: Float,
            sensitivity: Float
        ): Boolean {
            processedFrameCount.incrementAndGet()
            return triggerNextFrame.compareAndSet(true, false)
        }

        override fun reset() {
            resetCount.incrementAndGet()
        }

        override fun release() {
            releaseCount.incrementAndGet()
        }
    }

    private class FakeLiveAiRepository(
        var delayConnectMs: Long = 0L,
        var autoEmitConnected: Boolean = true
    ) : AiRepository {
        override val isPlaceholderMode: Boolean = false
        private val _events = kotlinx.coroutines.flow.MutableSharedFlow<LiveSessionEvent>(extraBufferCapacity = 32)
        override val events: kotlinx.coroutines.flow.Flow<LiveSessionEvent> = _events

        val connectCount = java.util.concurrent.atomic.AtomicInteger(0)
        val disconnectCount = java.util.concurrent.atomic.AtomicInteger(0)
        val interruptCount = java.util.concurrent.atomic.AtomicInteger(0)
        val audioChunksReceived = java.util.concurrent.atomic.AtomicInteger(0)
        val sentTexts = java.util.concurrent.CopyOnWriteArrayList<String>()
        val toolResponses = java.util.concurrent.CopyOnWriteArrayList<com.example.commands.ToolCallOutcome>()
        var lastInstruction: String? = null

        override suspend fun connect(systemInstruction: String) {
            connectCount.incrementAndGet()
            lastInstruction = systemInstruction
            if (delayConnectMs > 0L) {
                kotlinx.coroutines.delay(delayConnectMs)
            }
            if (autoEmitConnected) {
                _events.emit(LiveSessionEvent.Connected)
            }
        }

        override suspend fun sendAudioChunk16k(pcm16Le: ByteArray, bytesRead: Int) {
            audioChunksReceived.incrementAndGet()
        }

        override suspend fun sendTextTurn(text: String) {
            sentTexts.add(text)
            _events.emit(LiveSessionEvent.Transcript(isUser = true, text = text))
            _events.emit(LiveSessionEvent.TurnComplete)
        }

        override suspend fun sendToolResponses(responses: List<com.example.commands.ToolCallOutcome>) {
            toolResponses.addAll(responses)
        }

        override suspend fun endUserSpeechTurn() = Unit

        override suspend fun interruptTurn() {
            interruptCount.incrementAndGet()
            _events.emit(LiveSessionEvent.Interrupted)
        }

        override suspend fun disconnect() {
            disconnectCount.incrementAndGet()
            _events.emit(LiveSessionEvent.Disconnected)
        }

        suspend fun emitEvent(event: LiveSessionEvent) {
            _events.emit(event)
        }
    }

    private fun ensureOnline(app: Application, online: Boolean) {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val network = cm.activeNetwork
        if (network != null) {
            val caps = Shadows.shadowOf(cm.getNetworkCapabilities(network))
            if (online) {
                caps.addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                caps.addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } else {
                caps.removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                caps.removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
        }
    }

    private fun waitUntil(
        timeoutMs: Long = 3_000L,
        failureMessage: String = "Timeout aguardando condição de estado",
        predicate: () -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        val mainLooper = Shadows.shadowOf(android.os.Looper.getMainLooper())
        while (!predicate() && System.currentTimeMillis() < deadline) {
            mainLooper.idleFor(java.time.Duration.ofMillis(25))
            Thread.sleep(5)
        }
        mainLooper.idle()
        assertTrue(failureMessage, predicate())
    }

    @Test
    fun `integrated 12-step lifecycle succeeds from wake detection through Gemini voice turn and back to Sherpa standby`() = kotlinx.coroutines.runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ensureOnline(app, online = true)

        val fakeCapture = FakeAudioCapturePort()
        val fakeWake = FakeWakeWordEngine()
        val fakeRepo = FakeLiveAiRepository()

        val coordinator = JarvisCoordinator.createForTest(
            context = app,
            aiRepository = fakeRepo,
            wakeEngine = fakeWake,
            audioCapture = fakeCapture
        )

        // Passos 1-2: Serviço inicia e Sherpa-ONNX aguarda "Jarvis"
        coordinator.onServiceStarted()
        waitUntil {
            coordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD &&
                coordinator.snapshot.value.micOwner == com.example.model.MicOwner.WAKE_DETECTOR &&
                fakeCapture.isCapturing
        }
        assertEquals(0, fakeRepo.connectCount.get())
        assertEquals(com.example.model.GeminiConnectionState.DISCONNECTED, coordinator.snapshot.value.geminiState)

        // Passos 3-5: Frame de áudio dispara "Jarvis", detector pausa/libera, Gemini conecta
        fakeWake.triggerNextFrame.set(true)
        fakeCapture.emitFrame(rms = 0.4f)
        waitUntil {
            fakeRepo.connectCount.get() == 1 &&
                coordinator.snapshot.value.state == com.example.model.AssistantState.LISTENING &&
                coordinator.snapshot.value.micOwner == com.example.model.MicOwner.GEMINI_CONVERSATION &&
                fakeCapture.startCount.get() >= 2
        }
        assertTrue(fakeWake.releaseCount.get() >= 1)
        assertTrue(fakeCapture.lastEnableAec.get())
        assertEquals(AiRepository.JARVIS_SYSTEM_INSTRUCTION_PT_BR, fakeRepo.lastInstruction)
        assertTrue(fakeRepo.lastInstruction.orEmpty().contains("Você é Jarvis, assistente virtual pessoal."))
        assertTrue(fakeRepo.lastInstruction.orEmpty().contains("naturalidade, clareza e educação"))
        assertTrue(fakeRepo.lastInstruction.orEmpty().contains("perguntas simples e mais detalhado quando necessário"))

        // Passo 6: Usuário fala e áudio PCM 16 kHz é enviado ao Gemini Live
        fakeCapture.emitFrame(rms = 0.35f)
        waitUntil { fakeRepo.audioChunksReceived.get() >= 1 }
        assertTrue(fakeRepo.audioChunksReceived.get() >= 1)

        // Passos 7-8: Gemini responde em 24 kHz, usuário interrompe e conversa continua
        fakeRepo.emitEvent(LiveSessionEvent.AudioOutput24k(ByteArray(960)))
        waitUntil { coordinator.snapshot.value.state == com.example.model.AssistantState.RESPONDING }
        coordinator.interruptResponse()
        waitUntil {
            fakeRepo.interruptCount.get() == 1 &&
                coordinator.snapshot.value.state == com.example.model.AssistantState.LISTENING
        }
        fakeRepo.emitEvent(LiveSessionEvent.TurnComplete)
        waitUntil { coordinator.snapshot.value.state == com.example.model.AssistantState.LISTENING }

        // Passos 9-12: Encerramento fecha Gemini, libera recursos e Sherpa-ONNX volta a aguardar
        coordinator.endConversation()
        waitUntil {
            fakeRepo.disconnectCount.get() >= 1 &&
                coordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD &&
                coordinator.snapshot.value.micOwner == com.example.model.MicOwner.WAKE_DETECTOR &&
                coordinator.snapshot.value.geminiState == com.example.model.GeminiConnectionState.DISCONNECTED
        }
        assertEquals(1, fakeCapture.maxConcurrentCaptures.get())
        assertTrue(fakeWake.resetCount.get() >= 2)

        coordinator.onServiceStopped()
        waitUntil {
            !coordinator.snapshot.value.isServiceRunning &&
                coordinator.snapshot.value.micOwner == com.example.model.MicOwner.NONE
        }
    }

    @Test
    fun `prolonged silence auto-terminates Gemini conversation and returns to Sherpa standby`() = kotlinx.coroutines.runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ensureOnline(app, online = true)

        val fakeCapture = FakeAudioCapturePort()
        val fakeWake = FakeWakeWordEngine()
        val fakeRepo = FakeLiveAiRepository()

        val coordinator = JarvisCoordinator.createForTest(
            context = app,
            aiRepository = fakeRepo,
            wakeEngine = fakeWake,
            audioCapture = fakeCapture,
            silenceWarningDelayMs = 60L,
            inactivityTimeoutMs = 160L
        )

        coordinator.onServiceStarted()
        waitUntil { coordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD }

        coordinator.triggerWakeWordManually()
        waitUntil { coordinator.snapshot.value.state == com.example.model.AssistantState.LISTENING }

        // Aguarda aviso de silêncio e encerramento automático por inatividade
        waitUntil(timeoutMs = 2_000L) {
            fakeRepo.disconnectCount.get() >= 1 &&
                coordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD &&
                coordinator.snapshot.value.micOwner == com.example.model.MicOwner.WAKE_DETECTOR
        }
        assertEquals(com.example.model.GeminiConnectionState.DISCONNECTED, coordinator.snapshot.value.geminiState)
        assertEquals(1, fakeCapture.maxConcurrentCaptures.get())

        coordinator.onServiceStopped()
    }

    @Test
    fun `concurrent triggers during connecting or active conversation never open duplicate sessions or mics`() = kotlinx.coroutines.runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ensureOnline(app, online = true)

        val fakeCapture = FakeAudioCapturePort()
        val fakeWake = FakeWakeWordEngine()
        val fakeRepo = FakeLiveAiRepository(delayConnectMs = 120L)

        val coordinator = JarvisCoordinator.createForTest(
            context = app,
            aiRepository = fakeRepo,
            wakeEngine = fakeWake,
            audioCapture = fakeCapture
        )

        coordinator.onServiceStarted()
        waitUntil { coordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD }

        // Acionamentos concorrentes em sequência imediata
        coordinator.triggerWakeWordManually()
        coordinator.startManualConversation()
        coordinator.triggerWakeWordManually()

        waitUntil {
            coordinator.snapshot.value.state == com.example.model.AssistantState.LISTENING &&
                coordinator.snapshot.value.micOwner == com.example.model.MicOwner.GEMINI_CONVERSATION
        }
        assertEquals(1, fakeRepo.connectCount.get())
        assertEquals(1, fakeCapture.maxConcurrentCaptures.get())

        coordinator.onServiceStopped()
    }

    @Test
    fun `failure paths offline error, gemini disconnect, mic hardware error, and denied permission recover safely`() = kotlinx.coroutines.runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()

        // 1) Sem permissão RECORD_AUDIO -> mantém MICROPHONE_ERROR e MicOwner.NONE
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        ensureOnline(app, online = true)
        val noPermCapture = FakeAudioCapturePort()
        val noPermRepo = FakeLiveAiRepository()
        val noPermCoordinator = JarvisCoordinator.createForTest(
            context = app,
            aiRepository = noPermRepo,
            wakeEngine = FakeWakeWordEngine(),
            audioCapture = noPermCapture
        )
        noPermCoordinator.onServiceStarted()
        noPermCoordinator.triggerWakeWordManually()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(com.example.model.AssistantState.MICROPHONE_ERROR, noPermCoordinator.snapshot.value.state)
        assertEquals(com.example.model.MicOwner.NONE, noPermCoordinator.snapshot.value.micOwner)
        assertEquals(0, noPermRepo.connectCount.get())
        assertEquals(0, noPermCapture.startCount.get())
        noPermCoordinator.onServiceStopped()

        // 2) Dispositivo offline -> rejeita conexão Gemini, entra em INTERNET_ERROR e volta para Sherpa standby
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ensureOnline(app, online = false)
        val offlineCapture = FakeAudioCapturePort()
        val offlineRepo = FakeLiveAiRepository()
        val offlineCoordinator = JarvisCoordinator.createForTest(
            context = app,
            aiRepository = offlineRepo,
            wakeEngine = FakeWakeWordEngine(),
            audioCapture = offlineCapture,
            errorResumeDelayMs = 80L
        )
        offlineCoordinator.onServiceStarted()
        waitUntil { offlineCoordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD }
        offlineCoordinator.triggerWakeWordManually()
        waitUntil {
            offlineCoordinator.snapshot.value.state == com.example.model.AssistantState.INTERNET_ERROR &&
                offlineCoordinator.snapshot.value.micOwner == com.example.model.MicOwner.NONE
        }
        assertEquals(0, offlineRepo.connectCount.get())
        waitUntil {
            offlineCoordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD &&
                offlineCoordinator.snapshot.value.micOwner == com.example.model.MicOwner.WAKE_DETECTOR
        }
        offlineCoordinator.onServiceStopped()

        // 3) Erro de rede Gemini, GoAway inesperado e erro de microfone em conversa
        ensureOnline(app, online = true)
        val errCapture = FakeAudioCapturePort()
        val errRepo = FakeLiveAiRepository()
        val errCoordinator = JarvisCoordinator.createForTest(
            context = app,
            aiRepository = errRepo,
            wakeEngine = FakeWakeWordEngine(),
            audioCapture = errCapture,
            errorResumeDelayMs = 80L
        )
        errCoordinator.onServiceStarted()
        waitUntil { errCoordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD }

        // 3a) Erro Gemini -> INTERNET_ERROR -> retorno automático para AWAITING_WAKE_WORD
        errCoordinator.triggerWakeWordManually()
        waitUntil { errCoordinator.snapshot.value.state == com.example.model.AssistantState.LISTENING }
        errRepo.emitEvent(LiveSessionEvent.Error("HTTP 503"))
        waitUntil {
            errCoordinator.snapshot.value.state == com.example.model.AssistantState.INTERNET_ERROR &&
                errCoordinator.snapshot.value.micOwner == com.example.model.MicOwner.NONE
        }
        waitUntil {
            errCoordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD &&
                errCoordinator.snapshot.value.micOwner == com.example.model.MicOwner.WAKE_DETECTOR
        }

        // 3b) Desconexão inesperada (GoAway) -> limpa microfone e retoma Sherpa standby
        errCoordinator.triggerWakeWordManually()
        waitUntil { errCoordinator.snapshot.value.state == com.example.model.AssistantState.LISTENING }
        errRepo.emitEvent(LiveSessionEvent.Disconnected)
        waitUntil {
            errCoordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD &&
                errCoordinator.snapshot.value.micOwner == com.example.model.MicOwner.WAKE_DETECTOR &&
                errCoordinator.snapshot.value.geminiState == com.example.model.GeminiConnectionState.DISCONNECTED
        }

        // 3c) Erro de microfone durante conversa -> desconecta Gemini e entra em MICROPHONE_ERROR com MicOwner.NONE
        errCoordinator.triggerWakeWordManually()
        waitUntil {
            errCoordinator.snapshot.value.state == com.example.model.AssistantState.LISTENING &&
                errCoordinator.snapshot.value.micOwner == com.example.model.MicOwner.GEMINI_CONVERSATION
        }
        errCapture.emitMicError("Falha de leitura AudioRecord")
        waitUntil {
            errCoordinator.snapshot.value.state == com.example.model.AssistantState.MICROPHONE_ERROR &&
                errCoordinator.snapshot.value.micOwner == com.example.model.MicOwner.NONE &&
                errCoordinator.snapshot.value.geminiState == com.example.model.GeminiConnectionState.DISCONNECTED
        }

        assertEquals(1, errCapture.maxConcurrentCaptures.get())
        errCoordinator.onServiceStopped()
        waitUntil {
            !errCoordinator.snapshot.value.isServiceRunning &&
                errCoordinator.snapshot.value.micOwner == com.example.model.MicOwner.NONE
        }
    }

    @Test
    fun `voice command registry declares only allowlisted Jarvis functions`() {
        val declarations = com.example.commands.VoiceCommandRegistry.buildGeminiFunctionDeclarations()
        val names = declarations.map { decl ->
            val field = decl.javaClass.getDeclaredField("name")
            field.isAccessible = true
            field.get(decl) as String
        }.toSet()
        assertEquals(
            setOf(
                "get_device_datetime",
                "get_connection_status",
                "open_jarvis_screen",
                "update_jarvis_setting",
                "end_voice_conversation"
            ),
            names
        )
    }

    @Test
    fun `authorized voice commands execute cleanly, reject unauthorized Android control, and require explicit confirmation for sensitive changes`() = kotlinx.coroutines.runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_NETWORK_STATE
        )
        ensureOnline(app, online = true)

        val fakeCapture = FakeAudioCapturePort()
        val fakeWake = FakeWakeWordEngine()
        val fakeRepo = FakeLiveAiRepository()

        val coordinator = JarvisCoordinator.createForTest(
            context = app,
            aiRepository = fakeRepo,
            wakeEngine = fakeWake,
            audioCapture = fakeCapture
        )

        coordinator.onServiceStarted()
        waitUntil { coordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD }

        coordinator.triggerWakeWordManually()
        waitUntil { coordinator.snapshot.value.state == com.example.model.AssistantState.LISTENING }

        // 1. Consulta hora/data + estado da conexão + abrir tela do próprio Jarvis + alterar volume (não sensível)
        fakeRepo.emitEvent(
            LiveSessionEvent.ToolCallsRequested(
                listOf(
                    com.example.commands.ToolCallRequest(
                        callId = "c1",
                        name = "get_device_datetime",
                        args = mapOf("format" to kotlinx.serialization.json.JsonPrimitive("full"))
                    ),
                    com.example.commands.ToolCallRequest(
                        callId = "c2",
                        name = "get_connection_status",
                        args = emptyMap()
                    ),
                    com.example.commands.ToolCallRequest(
                        callId = "c3",
                        name = "open_jarvis_screen",
                        args = mapOf("screen" to kotlinx.serialization.json.JsonPrimitive("settings"))
                    ),
                    com.example.commands.ToolCallRequest(
                        callId = "c4",
                        name = "update_jarvis_setting",
                        args = mapOf(
                            "setting_key" to kotlinx.serialization.json.JsonPrimitive("playback_volume"),
                            "value" to kotlinx.serialization.json.JsonPrimitive(0.45f)
                        )
                    )
                )
            )
        )

        waitUntil { fakeRepo.toolResponses.size >= 4 }
        val byId = fakeRepo.toolResponses.associateBy { it.callId }
        assertTrue(byId.getValue("c1").success)
        assertTrue(byId.getValue("c1").responseJson["time"].toString().isNotBlank())
        assertTrue(byId.getValue("c2").success)
        assertTrue(byId.getValue("c2").responseJson["online"].toString() == "true")
        assertTrue(byId.getValue("c3").success)
        assertEquals(com.example.model.JarvisScreenTarget.SETTINGS, coordinator.snapshot.value.pendingScreenNavigation)
        coordinator.consumeScreenNavigation()
        assertNull(coordinator.snapshot.value.pendingScreenNavigation)
        assertTrue(byId.getValue("c4").success)

        // 2. Comando não autorizado (controle irrestrito do Android) & parâmetro inválido são rejeitados e respondidos ao Gemini
        fakeRepo.emitEvent(
            LiveSessionEvent.ToolCallsRequested(
                listOf(
                    com.example.commands.ToolCallRequest(
                        callId = "bad1",
                        name = "launch_external_app",
                        args = mapOf("package" to kotlinx.serialization.json.JsonPrimitive("com.android.settings"))
                    ),
                    com.example.commands.ToolCallRequest(
                        callId = "bad2",
                        name = "open_jarvis_screen",
                        args = mapOf("screen" to kotlinx.serialization.json.JsonPrimitive("android_system_settings"))
                    ),
                    com.example.commands.ToolCallRequest(
                        callId = "bad3",
                        name = "update_jarvis_setting",
                        args = mapOf(
                            "setting_key" to kotlinx.serialization.json.JsonPrimitive("playback_volume"),
                            "value" to kotlinx.serialization.json.JsonPrimitive(2.5f)
                        )
                    )
                )
            )
        )
        waitUntil { fakeRepo.toolResponses.size >= 7 }
        val rejectedById = fakeRepo.toolResponses.associateBy { it.callId }
        assertFalse(rejectedById.getValue("bad1").success)
        assertEquals("UNAUTHORIZED_COMMAND", rejectedById.getValue("bad1").errorCode)
        assertFalse(rejectedById.getValue("bad2").success)
        assertEquals("INVALID_ARGUMENTS", rejectedById.getValue("bad2").errorCode)
        assertFalse(rejectedById.getValue("bad3").success)
        assertEquals("INVALID_ARGUMENTS", rejectedById.getValue("bad3").errorCode)

        // 3. Ação sensível (auto_start_boot) exige confirmação explícita e NÃO aplica antes do usuário confirmar
        fakeRepo.emitEvent(
            LiveSessionEvent.ToolCallsRequested(
                listOf(
                    com.example.commands.ToolCallRequest(
                        callId = "sens1",
                        name = "update_jarvis_setting",
                        args = mapOf(
                            "setting_key" to kotlinx.serialization.json.JsonPrimitive("auto_start_boot"),
                            "value" to kotlinx.serialization.json.JsonPrimitive(false)
                        )
                    )
                )
            )
        )
        waitUntil { coordinator.snapshot.value.pendingConfirmation != null && fakeRepo.toolResponses.size >= 8 }
        val sensOutcome = fakeRepo.toolResponses.first { it.callId == "sens1" }
        assertFalse(sensOutcome.success)
        assertEquals("CONFIRMATION_REQUIRED", sensOutcome.errorCode)

        // Usuário confirma explicitamente -> aplica e limpa pendência
        coordinator.confirmPendingCommand()
        waitUntil {
            coordinator.snapshot.value.pendingConfirmation == null &&
                fakeRepo.sentTexts.any { it.contains("confirmou a ação") }
        }

        // 4. Comando end_voice_conversation responde ao Gemini e encerra a sessão retornando para Sherpa standby
        fakeRepo.emitEvent(
            LiveSessionEvent.ToolCallsRequested(
                listOf(
                    com.example.commands.ToolCallRequest(
                        callId = "end1",
                        name = "end_voice_conversation",
                        args = mapOf("reason" to kotlinx.serialization.json.JsonPrimitive("Usuário se despediu"))
                    )
                )
            )
        )
        waitUntil {
            fakeRepo.toolResponses.any { it.callId == "end1" && it.success } &&
                fakeRepo.disconnectCount.get() >= 1 &&
                coordinator.snapshot.value.state == com.example.model.AssistantState.AWAITING_WAKE_WORD &&
                coordinator.snapshot.value.micOwner == com.example.model.MicOwner.WAKE_DETECTOR
        }

        coordinator.onServiceStopped()
    }

    @Test
    fun `voice command rejects execution when required permission is missing or bridge throws`() = kotlinx.coroutines.runBlocking {
        val bridge = object : com.example.commands.VoiceCommandBridge {
            override fun hasPermission(permission: com.example.commands.CommandPermission): Boolean {
                return permission != com.example.commands.CommandPermission.ACCESS_NETWORK_STATE
            }

            override fun readConnectionSnapshot() =
                com.example.commands.ConnectionStatusInfo(true, true, "wifi", "CONNECTED", "LISTENING")

            override fun requestOpenScreen(screen: com.example.model.JarvisScreenTarget): Boolean {
                throw IllegalStateException("Falha simulada na navegação")
            }

            override suspend fun applyNonSensitiveSetting(key: String, value: String) =
                com.example.commands.SettingApplyResult.Applied("ok")

            override suspend fun applyConfirmedSensitiveSetting(key: String, value: String) =
                com.example.commands.SettingApplyResult.Applied("ok")

            override fun enqueueSensitiveConfirmation(confirmation: com.example.model.PendingCommandConfirmation) = Unit
            override fun scheduleEndConversation(reason: String) = Unit
        }

        val executor = com.example.commands.VoiceCommandExecutor(bridge)
        val missingPerm = executor.execute(
            com.example.commands.ToolCallRequest("p1", "get_connection_status", emptyMap())
        )
        assertFalse(missingPerm.success)
        assertEquals("PERMISSION_DENIED", missingPerm.errorCode)

        val failedExec = executor.execute(
            com.example.commands.ToolCallRequest(
                "p2",
                "open_jarvis_screen",
                mapOf("screen" to kotlinx.serialization.json.JsonPrimitive("settings"))
            )
        )
        assertFalse(failedExec.success)
        assertEquals("EXECUTION_FAILED", failedExec.errorCode)
    }
}
