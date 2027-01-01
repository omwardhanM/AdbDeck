package io.github.omwardhanm.adbdeck

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.omwardhanm.adbdeck.state.ActiveSheet
import io.github.omwardhanm.adbdeck.state.AdbDeckViewModel
import io.github.omwardhanm.adbdeck.state.ThemeMode
import io.github.omwardhanm.adbdeck.ui.screens.AppsSheet
import io.github.omwardhanm.adbdeck.ui.screens.DeviceBaySheet
import io.github.omwardhanm.adbdeck.ui.screens.KeyboardSheet
import io.github.omwardhanm.adbdeck.ui.screens.PairingSheet
import io.github.omwardhanm.adbdeck.ui.screens.RemoteScreen
import io.github.omwardhanm.adbdeck.ui.screens.SettingsSheet
import io.github.omwardhanm.adbdeck.ui.theme.ExpressiveAdbDeckTheme

class MainActivity : ComponentActivity() {
    private val viewModel: AdbDeckViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDark = when (state.themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            LaunchedEffect(useDark) {
                val style = if (useDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }

            ExpressiveAdbDeckTheme(
                themeMode = state.themeMode,
                dynamicColor = state.dynamicColor,
                hapticsEnabled = state.hapticsEnabled
            ) {
                RemoteScreen(
                    state = state,
                    onOpenSheet = viewModel::openSheet,
                    onSendKey = viewModel::sendKey,
                    onKeyDown = viewModel::keyDown,
                    onKeyUp = viewModel::keyUp,
                    onSelectTab = viewModel::setActiveTab,
                    onLaunchShortcut = viewModel::launchShortcut,
                    onOpenPairing = viewModel::openPairingForDevice,
                    onReconnectActive = { state.deck.activeDeviceId?.let(viewModel::reconnectDevice) },
                    onDismissBanner = viewModel::dismissBanner
                )

                when (state.activeSheet) {
                    ActiveSheet.NONE -> Unit
                    ActiveSheet.DEVICES -> DeviceBaySheet(
                        state = state,
                        onDismiss = viewModel::closeSheet,
                        onSelectDevice = viewModel::selectDevice,
                        onDisconnectDevice = viewModel::disconnectDevice,
                        onReconnectDevice = viewModel::reconnectDevice,
                        onRenameDevice = viewModel::renameDevice,
                        onRemoveDevice = viewModel::removeDevice,
                        onOpenPairing = viewModel::openPairingForDevice,
                        onAdoptDiscovered = viewModel::adoptDiscovered,
                        onAddManualDevice = { endpoint, name, protocol, pairingPort, cb ->
                            viewModel.addManualDevice(endpoint, name, protocol, pairingPort, onResult = cb)
                        },
                        onScanDevices = { viewModel.scanDevices() },
                        onCancelScan = viewModel::cancelScan
                    )
                    ActiveSheet.PAIRING -> {
                        val pairing = state.pairing
                        if (pairing != null) {
                            PairingSheet(
                                pairing = pairing,
                                onSubmit = viewModel::submitPairingSecret,
                                onCancel = viewModel::cancelPairing
                            )
                        }
                    }
                    ActiveSheet.APPS -> AppsSheet(
                        state = state,
                        onDismiss = viewModel::closeSheet,
                        onRefreshApps = viewModel::refreshInstalledApps,
                        onSearchChange = viewModel::updateAppSearchQuery,
                        onLaunchApp = viewModel::launchApp,
                        onLaunchShortcut = viewModel::launchShortcut,
                        onTogglePin = viewModel::togglePinApp,
                        onMoveShortcut = viewModel::moveShortcut,
                        onRemoveShortcut = viewModel::removeShortcut,
                        onReconnectActive = { state.deck.activeDeviceId?.let(viewModel::reconnectDevice) }
                    )
                    ActiveSheet.KEYBOARD -> KeyboardSheet(
                        textSkipWarning = state.textSkipWarning,
                        onDismiss = viewModel::closeSheet,
                        onSendText = viewModel::sendText,
                        onSendKey = viewModel::sendKey
                    )
                    ActiveSheet.SETTINGS -> SettingsSheet(
                        state = state,
                        onDismiss = viewModel::closeSheet,
                        onThemeModeChange = viewModel::setThemeMode,
                        onDynamicColorChange = viewModel::setDynamicColor,
                        onHapticsChange = viewModel::setHapticsEnabled,
                        onKeepRunningInBackgroundChange = viewModel::setKeepRunningInBackground,
                        onShowRunningNotificationChange = viewModel::setShowRunningNotification,
                        onRefreshPowerState = viewModel::refreshPowerState,
                        onCheckForUpdates = viewModel::checkForUpdates
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.onForeground()
    }

    override fun onStop() {
        super.onStop()
        viewModel.onBackground()
    }
}
