package com.example.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.SettingsRepository
import com.example.diagnostics.DiagnosticLevel
import com.example.diagnostics.JarvisDiagnostics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"
        private const val BOOT_PROMPT_NOTIFICATION_ID = 1002
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = SettingsRepository(context).settingsFlow.first()
                val hasMic = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED

                if (!settings.autoStartOnBoot || !hasMic) {
                    return@launch
                }

                // No Android 11+, iniciar FGS de microfone direto do BOOT_COMPLETED pode ser bloqueado
                // pelo sistema. Tentamos iniciar e, se bloqueado, exibimos notificação para abrir o app.
                try {
                    WakeService.start(context)
                    JarvisDiagnostics.log(DiagnosticLevel.INFO, TAG, "WakeService iniciado após boot.")
                } catch (e: Exception) {
                    JarvisDiagnostics.log(
                        DiagnosticLevel.WARN,
                        TAG,
                        "Android restringiu microfone em segundo plano no boot (${e.javaClass.simpleName})."
                    )
                    showTapToResumeNotification(context)
                }
            } finally {
                pendingResult?.finish()
            }
        }
    }

    private fun showTapToResumeNotification(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                WakeService.CHANNEL_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }

        val launchIntent = PendingIntent.getActivity(
            context,
            10,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, WakeService.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(context.getString(R.string.notification_title))
            .setContentText(context.getString(R.string.notification_boot_tap_to_start))
            .setContentIntent(launchIntent)
            .setAutoCancel(true)
            .build()

        manager.notify(BOOT_PROMPT_NOTIFICATION_ID, notification)
    }
}
