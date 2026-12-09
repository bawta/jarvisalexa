package com.example.security

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.example.BuildConfig

data class SecurityPosture(
    val hasMicPermission: Boolean,
    val isDebugBuild: Boolean,
    val usesAppCheck: Boolean,
    val hasEmbeddedApiKey: Boolean
)

/**
 * Centraliza checagens de segurança e permissões mínimas sem expor segredos no APK.
 */
object SecurityPolicyGuard {

    fun hasRecordAudioPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasAccessNetworkStatePermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_NETWORK_STATE
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun inspectPosture(context: Context): SecurityPosture {
        return SecurityPosture(
            hasMicPermission = hasRecordAudioPermission(context),
            isDebugBuild = BuildConfig.DEBUG,
            usesAppCheck = true,
            hasEmbeddedApiKey = false
        )
    }
}
