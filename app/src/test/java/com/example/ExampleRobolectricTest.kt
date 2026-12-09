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
}
