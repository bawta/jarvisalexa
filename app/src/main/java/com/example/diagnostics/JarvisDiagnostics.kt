package com.example.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class DiagnosticLevel { INFO, WARN, ERROR }

data class DiagnosticLogEntry(
    val timestamp: String,
    val level: DiagnosticLevel,
    val tag: String,
    val message: String
)

data class DeviceDiagnosticSummary(
    val androidVersion: String,
    val sdkInt: Int,
    val supportedAbis: String,
    val totalRamMb: Long,
    val availRamMb: Long,
    val isLowRamDevice: Boolean
)

/**
 * Logger em anel com capacidade fixa (40 entradas) e leitura real de memória/ABI para diagnóstico
 * sem acumular histórico infinito na RAM da Echo Show 5.
 */
object JarvisDiagnostics {

    private const val MAX_ENTRIES = 40
    private val lock = Any()
    private val buffer = ArrayDeque<DiagnosticLogEntry>(MAX_ENTRIES)
    private val timeFormatter = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(level: DiagnosticLevel, tag: String, message: String, throwable: Throwable? = null) {
        when (level) {
            DiagnosticLevel.INFO -> Log.i(tag, message)
            DiagnosticLevel.WARN -> Log.w(tag, message, throwable)
            DiagnosticLevel.ERROR -> Log.e(tag, message, throwable)
        }
        val entry = DiagnosticLogEntry(
            timestamp = synchronized(lock) { timeFormatter.format(Date()) },
            level = level,
            tag = tag,
            message = message
        )
        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
        }
    }

    fun recentLogs(): List<DiagnosticLogEntry> = synchronized(lock) { buffer.toList() }

    fun readDeviceSummary(context: Context): DeviceDiagnosticSummary {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)

        return DeviceDiagnosticSummary(
            androidVersion = Build.VERSION.RELEASE ?: "Desconhecida",
            sdkInt = Build.VERSION.SDK_INT,
            supportedAbis = Build.SUPPORTED_ABIS.joinToString(", "),
            totalRamMb = memInfo.totalMem / (1024L * 1024L),
            availRamMb = memInfo.availMem / (1024L * 1024L),
            isLowRamDevice = am.isLowRamDevice
        )
    }
}
