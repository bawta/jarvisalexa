package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import com.example.model.AssistantState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class WakeService : Service() {

    companion object {
        private const val TAG = "WakeService"
        const val CHANNEL_ID = "jarvis_wake_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.example.jarvis.action.START"
        const val ACTION_STOP = "com.example.jarvis.action.STOP"
        const val ACTION_SIMULATE_WAKE = "com.example.jarvis.action.SIMULATE_WAKE"

        fun start(context: Context) {
            val intent = Intent(context, WakeService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, WakeService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                JarvisDiagnostics.log(
                    DiagnosticLevel.WARN,
                    TAG,
                    "Stop fallback: serviço já inativo (${e.javaClass.simpleName})."
                )
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var coordinator: JarvisCoordinator
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenReceiverRegistered = false

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    val hasWakeLock = wakeLock?.isHeld == true
                    JarvisDiagnostics.log(
                        DiagnosticLevel.INFO,
                        TAG,
                        "Tela apagada (PARTIAL_WAKE_LOCK=$hasWakeLock)."
                    )
                }

                Intent.ACTION_SCREEN_ON -> {
                    JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "Tela acesa.")
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        coordinator = JarvisCoordinator.getInstance(applicationContext)
        createNotificationChannel()
        registerScreenReceiver()

        serviceScope.launch {
            coordinator.settingsRepository.settingsFlow
                .map { it.keepScreenOffWakeLock }
                .distinctUntilChanged()
                .collect { keepWakeLock ->
                    updateWakeLock(keepWakeLock)
                }
        }

        serviceScope.launch {
            coordinator.snapshot
                .map { it.state }
                .distinctUntilChanged()
                .collect { state ->
                    val manager = getSystemService(NotificationManager::class.java)
                    manager.notify(NOTIFICATION_ID, buildNotification(state))
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                coordinator.onServiceStopped()
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_SIMULATE_WAKE -> {
                if (ensureForegroundMicrophone()) {
                    coordinator.onServiceStarted()
                    coordinator.triggerWakeWordManually()
                }
                return START_STICKY
            }

            else -> {
                if (intent == null) {
                    JarvisDiagnostics.log(
                        DiagnosticLevel.WARN,
                        TAG,
                        "WakeService reiniciado pelo sistema (START_STICKY)."
                    )
                }
                if (!ensureForegroundMicrophone()) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                coordinator.onServiceStarted()
                return START_STICKY
            }
        }
    }

    override fun onDestroy() {
        unregisterScreenReceiver()
        releaseWakeLock()
        coordinator.onServiceStopped()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureForegroundMicrophone(): Boolean {
        val micGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!micGranted) {
            JarvisDiagnostics.log(
                DiagnosticLevel.WARN,
                TAG,
                "RECORD_AUDIO não concedida; não é possível iniciar foreground service de microfone."
            )
            coordinator.refreshPermissionState()
            return false
        }

        val notification = buildNotification(coordinator.snapshot.value.state)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (e: SecurityException) {
            JarvisDiagnostics.log(
                DiagnosticLevel.ERROR,
                TAG,
                "Restrição Android 11+ impediu microfone em primeiro plano",
                e
            )
            coordinator.refreshPermissionState()
            false
        } catch (e: IllegalStateException) {
            JarvisDiagnostics.log(
                DiagnosticLevel.ERROR,
                TAG,
                "Falha ao promover serviço para primeiro plano",
                e
            )
            false
        }
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(screenStateReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        try {
            unregisterReceiver(screenStateReceiver)
        } catch (_: Exception) {
        } finally {
            screenReceiverRegistered = false
        }
    }

    private fun updateWakeLock(enabled: Boolean) {
        if (enabled) {
            if (wakeLock?.isHeld != true) {
                val powerManager = getSystemService(PowerManager::class.java)
                wakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "Jarvis::WakeListeningLock"
                ).apply {
                    setReferenceCounted(false)
                    acquire()
                }
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "PARTIAL_WAKE_LOCK adquirido.")
            }
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "PARTIAL_WAKE_LOCK liberado.")
            }
        } catch (_: Exception) {
        } finally {
            wakeLock = null
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(state: AssistantState): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val simulateIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, WakeService::class.java).apply { action = ACTION_SIMULATE_WAKE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, WakeService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val statusText = when (state) {
            AssistantState.INITIALIZING -> getString(R.string.state_initializing)
            AssistantState.AWAITING_WAKE_WORD -> getString(R.string.state_awaiting_wake)
            AssistantState.WAKE_WORD_DETECTED -> getString(R.string.state_wake_detected)
            AssistantState.CONNECTING_GEMINI -> getString(R.string.state_connecting_gemini)
            AssistantState.LISTENING -> getString(R.string.state_listening)
            AssistantState.PROCESSING -> getString(R.string.state_processing)
            AssistantState.RESPONDING -> getString(R.string.state_responding)
            AssistantState.DISCONNECTED -> getString(R.string.state_disconnected)
            AssistantState.MICROPHONE_ERROR -> getString(R.string.state_mic_error)
            AssistantState.INTERNET_ERROR -> getString(R.string.state_internet_error)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(statusText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, getString(R.string.notification_action_talk), simulateIntent)
            .addAction(0, getString(R.string.notification_action_stop), stopIntent)
            .build()
    }
}
