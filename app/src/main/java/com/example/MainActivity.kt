package com.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.model.JarvisScreenTarget
import com.example.security.configureAppCheck
import com.example.ui.MainViewModel
import com.example.ui.screens.JarvisDashboardScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.JarvisTheme

private const val ROUTE_DASHBOARD = "dashboard"
private const val ROUTE_SETTINGS = "settings"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        enableEdgeToEdge()

        setContent {
            JarvisTheme {
                val viewModel: MainViewModel = viewModel()
                val snapshot by viewModel.uiSnapshot.collectAsStateWithLifecycle()
                val settings by viewModel.settings.collectAsStateWithLifecycle()
                val navController = rememberNavController()

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    viewModel.onPermissionsResult()
                }

                val requestRequiredPermissions = {
                    val required = buildList {
                        add(Manifest.permission.RECORD_AUDIO)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }.toTypedArray()
                    permissionLauncher.launch(required)
                }

                LaunchedEffect(Unit) {
                    if (snapshot.hasMicPermission) {
                        viewModel.startWakeService()
                    } else {
                        requestRequiredPermissions()
                    }
                }

                LaunchedEffect(snapshot.pendingScreenNavigation) {
                    val target = snapshot.pendingScreenNavigation ?: return@LaunchedEffect
                    val destination = when (target) {
                        JarvisScreenTarget.DASHBOARD -> ROUTE_DASHBOARD
                        JarvisScreenTarget.SETTINGS -> ROUTE_SETTINGS
                    }
                    if (navController.currentDestination?.route != destination) {
                        navController.navigate(destination) {
                            launchSingleTop = true
                        }
                    }
                    viewModel.consumeScreenNavigation()
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_DASHBOARD
                ) {
                    composable(ROUTE_DASHBOARD) {
                        JarvisDashboardScreen(
                            snapshot = snapshot,
                            enableAudioPlayback = settings.enableAudioPlayback,
                            playbackVolume = settings.playbackVolume,
                            onRequestMicPermission = requestRequiredPermissions,
                            onStartService = viewModel::startWakeService,
                            onStopService = viewModel::stopWakeService,
                            onStartConversation = viewModel::startManualConversation,
                            onEndConversation = viewModel::endConversation,
                            onInterruptResponse = viewModel::interruptResponse,
                            onConfirmPendingCommand = viewModel::confirmPendingCommand,
                            onCancelPendingCommand = viewModel::cancelPendingCommand,
                            onTogglePlayback = {
                                viewModel.setEnableAudioPlayback(!settings.enableAudioPlayback)
                            },
                            onVolumeChange = viewModel::setPlaybackVolume,
                            onSendTextCommand = viewModel::sendTextCommand,
                            onOpenSettings = { navController.navigate(ROUTE_SETTINGS) }
                        )
                    }

                    composable(ROUTE_SETTINGS) {
                        SettingsScreen(
                            settings = settings,
                            isKwsModelBundled = snapshot.isKwsModelBundled,
                            onSensitivityChange = viewModel::setWakeSensitivity,
                            onAutoStartOnBootChange = viewModel::setAutoStartOnBoot,
                            onKeepWakeLockChange = viewModel::setKeepScreenOffWakeLock,
                            onAudioSourceChange = viewModel::setAudioInputSource,
                            onPlaybackChange = viewModel::setEnableAudioPlayback,
                            onVolumeChange = viewModel::setPlaybackVolume,
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}
