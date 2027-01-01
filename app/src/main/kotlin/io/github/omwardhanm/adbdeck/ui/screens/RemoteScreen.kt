package io.github.omwardhanm.adbdeck.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.omwardhanm.adbdeck.state.ActiveSheet
import io.github.omwardhanm.adbdeck.state.DeckTab
import io.github.omwardhanm.adbdeck.state.DeckUiFormat
import io.github.omwardhanm.adbdeck.state.DeckUiState
import io.github.omwardhanm.adbdeck.ui.components.ExpressiveBannerPill
import io.github.omwardhanm.adbdeck.ui.components.ExpressiveConnectedToggleRow
import io.github.omwardhanm.adbdeck.ui.components.ExpressiveDpad
import io.github.omwardhanm.adbdeck.ui.components.ExpressiveRocker
import io.github.omwardhanm.adbdeck.ui.components.ProtocolBadge
import io.github.omwardhanm.adbdeck.ui.components.RemoteGlyph
import io.github.omwardhanm.adbdeck.ui.components.RemoteIcon
import io.github.omwardhanm.adbdeck.ui.components.StatusDot
import io.github.omwardhanm.adbdeck.ui.components.connectedActionButtonShapes
import io.github.omwardhanm.adbdeck.ui.theme.LocalHapticsEnabled
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.RemoteKey

private val NUM_ROWS = listOf(
    listOf("1" to RemoteKey.DIGIT_1, "2" to RemoteKey.DIGIT_2, "3" to RemoteKey.DIGIT_3),
    listOf("4" to RemoteKey.DIGIT_4, "5" to RemoteKey.DIGIT_5, "6" to RemoteKey.DIGIT_6),
    listOf("7" to RemoteKey.DIGIT_7, "8" to RemoteKey.DIGIT_8, "9" to RemoteKey.DIGIT_9),
    listOf("*" to RemoteKey.STAR, "0" to RemoteKey.DIGIT_0, "#" to RemoteKey.POUND)
)

private val STB_COLOR_KEYS = listOf(
    Triple(Color(0xFFE05248), "Red", RemoteKey.PROG_RED),
    Triple(Color(0xFF34B36D), "Green", RemoteKey.PROG_GREEN),
    Triple(Color(0xFFE5AE2E), "Yellow", RemoteKey.PROG_YELLOW),
    Triple(Color(0xFF3E7CE5), "Blue", RemoteKey.PROG_BLUE)
)

private val MEDIA_EXTRAS = listOf(
    Triple(RemoteGlyph.CAPTION, "Captions", RemoteKey.CAPTIONS),
    Triple(RemoteGlyph.APP_SWITCH, "Recents", RemoteKey.APP_SWITCH),
    Triple(RemoteGlyph.ALL_APPS, "All apps", RemoteKey.ALL_APPS),
    Triple(null, "TV settings", RemoteKey.SETTINGS)
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RemoteScreen(
    state: DeckUiState,
    onOpenSheet: (ActiveSheet) -> Unit,
    onSendKey: (RemoteKey, PressMode) -> Unit,
    onKeyDown: (RemoteKey) -> Unit,
    onKeyUp: (RemoteKey) -> Unit,
    onSelectTab: (DeckTab) -> Unit,
    onLaunchShortcut: (String) -> Unit,
    onOpenPairing: (DeviceId) -> Unit,
    onReconnectActive: () -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticsEnabled.current
    val context = LocalContext.current
    val view = LocalView.current
    var powerMenuOpen by remember { mutableStateOf(false) }
    val inputEnabled = state.activeDeviceConnected
    val active = state.deck.activeDevice
    val canReconnect = active != null &&
        (active.status is ConnectionStatus.Disconnected || active.status is ConnectionStatus.Error)
    val stageScrollState = rememberScrollState()

    LaunchedEffect(inputEnabled) {
        if (!inputEnabled) powerMenuOpen = false
    }
    LaunchedEffect(state.activeTab) {
        stageScrollState.scrollTo(0)
    }

    fun tick() {
        if (haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(cs.background)
            .safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .widthIn(max = 430.dp)
                .fillMaxSize()
        ) {
            val compact = maxHeight < 760.dp
            val veryShort = maxHeight < 680.dp
            val dpadSize: Dp = when {
                veryShort -> 182.dp
                compact -> 196.dp
                else -> 218.dp
            }
            val rockerHeight: Dp = when {
                veryShort -> 122.dp
                compact -> 134.dp
                else -> 146.dp
            }

            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // ── Top Expressive Bar (pinned) ──────────────────────────────
                TopDeviceBar(
                    state = state,
                    inputEnabled = inputEnabled,
                    canReconnect = canReconnect,
                    powerMenuOpen = powerMenuOpen,
                    onDeviceClick = {
                        tick()
                        if (active?.status is ConnectionStatus.AwaitingAuthorization) {
                            onOpenPairing(active.device.id)
                        } else {
                            onOpenSheet(ActiveSheet.DEVICES)
                        }
                    },
                    onReconnect = { tick(); onReconnectActive() },
                    onPowerTap = { tick(); onSendKey(RemoteKey.POWER, PressMode.TAP) },
                    onPowerMenuToggle = { powerMenuOpen = it },
                    onWake = { powerMenuOpen = false; tick(); onSendKey(RemoteKey.WAKEUP, PressMode.TAP) },
                    onSleep = { powerMenuOpen = false; tick(); onSendKey(RemoteKey.SLEEP, PressMode.TAP) },
                    onForcePower = { powerMenuOpen = false; tick(); onSendKey(RemoteKey.POWER, PressMode.LONG_PRESS) },
                    modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp)
                )

                // ── Scrollable Stage (zero overlap with bottom chrome) ───────
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(stageScrollState)
                            .padding(vertical = if (compact) 4.dp else 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        AnimatedContent(
                            targetState = state.activeTab,
                            transitionSpec = { fadeIn() togetherWith fadeOut() },
                            label = "remoteStage"
                        ) { tab ->
                            when (tab) {
                                DeckTab.DECK -> DeckStage(
                                    state = state,
                                    dpadSize = dpadSize,
                                    rockerHeight = rockerHeight,
                                    compact = compact,
                                    enabled = inputEnabled,
                                    onKeyDown = onKeyDown,
                                    onKeyUp = onKeyUp,
                                    onSendKey = { key, mode -> tick(); onSendKey(key, mode) },
                                    onLaunchShortcut = { tick(); onLaunchShortcut(it) },
                                    onOpenApps = { tick(); onOpenSheet(ActiveSheet.APPS) }
                                )
                                DeckTab.NUM -> NumStage(
                                    state = state,
                                    compact = compact,
                                    enabled = inputEnabled,
                                    onKeyDown = onKeyDown,
                                    onKeyUp = onKeyUp,
                                    onSendKey = { tick(); onSendKey(it, PressMode.TAP) }
                                )
                                DeckTab.MEDIA -> MediaStage(
                                    state = state,
                                    compact = compact,
                                    enabled = inputEnabled,
                                    onKeyDown = onKeyDown,
                                    onKeyUp = onKeyUp,
                                    onSendKey = { tick(); onSendKey(it, PressMode.TAP) },
                                    onLaunchShortcut = { tick(); onLaunchShortcut(it) },
                                    onOpenApps = { tick(); onOpenSheet(ActiveSheet.APPS) }
                                )
                            }
                        }
                    }
                }

                // ── Pinned Nav Row: Back · Home · Menu ───────────────────────
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
                ) {
                    FilledTonalButton(
                        onClick = { tick(); onSendKey(RemoteKey.BACK, PressMode.TAP) },
                        enabled = inputEnabled,
                        shapes = connectedActionButtonShapes(0, 2),
                        contentPadding = PaddingValues(vertical = 12.dp),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        RemoteIcon(RemoteGlyph.BACK, size = 20.dp, contentDescription = "Back")
                    }
                    FilledTonalButton(
                        onClick = { tick(); onSendKey(RemoteKey.HOME, PressMode.TAP) },
                        enabled = inputEnabled,
                        shapes = connectedActionButtonShapes(1, 2),
                        contentPadding = PaddingValues(vertical = 12.dp),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        RemoteIcon(RemoteGlyph.HOME, size = 20.dp, contentDescription = "Home")
                    }
                    FilledTonalButton(
                        onClick = { tick(); onSendKey(RemoteKey.MENU, PressMode.TAP) },
                        enabled = inputEnabled,
                        shapes = connectedActionButtonShapes(2, 2),
                        contentPadding = PaddingValues(vertical = 12.dp),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        RemoteIcon(RemoteGlyph.MENU, size = 20.dp, contentDescription = "Menu")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // ── Pinned Connected Sub-Deck Switcher (tonal highlight) ─────
                ExpressiveConnectedToggleRow(
                    options = DeckTab.entries,
                    selected = state.activeTab,
                    labelOf = { it.label },
                    onSelect = onSelectTab,
                    useTonalSelectedColors = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                )

                // ── Docked M3 Expressive Floating Toolbar + Cast FAB ─────────
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    HorizontalFloatingToolbar(
                        expanded = true,
                        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
                            toolbarContainerColor = cs.surfaceContainerHigh
                        ),
                        expandedShadowElevation = 6.dp,
                        floatingActionButton = {
                            FloatingToolbarDefaults.VibrantFloatingActionButton(
                                onClick = {
                                    tick()
                                    openCastSettings(context)
                                }
                            ) {
                                RemoteIcon(
                                    glyph = RemoteGlyph.CAST,
                                    size = 22.dp,
                                    contentDescription = "Cast screen"
                                )
                            }
                        }
                    ) {
                        IconButton(
                            onClick = { tick(); onOpenSheet(ActiveSheet.APPS) },
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            RemoteIcon(RemoteGlyph.APPS, size = 21.dp, contentDescription = "Apps and shortcuts")
                        }
                        IconButton(
                            onClick = { tick(); onOpenSheet(ActiveSheet.KEYBOARD) },
                            shapes = IconButtonDefaults.shapes(),
                            enabled = inputEnabled
                        ) {
                            RemoteIcon(RemoteGlyph.KEYBOARD, size = 21.dp, contentDescription = "Keyboard input")
                        }
                        IconButton(
                            onClick = { tick(); onOpenSheet(ActiveSheet.SETTINGS) },
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                        }
                    }
                }
            }

            // ── Floating Banner Pill (above bottom toolbar) ──────────────────
            AnimatedVisibility(
                visible = state.banner != null,
                enter = slideInVertically { it / 2 } + fadeIn(),
                exit = slideOutVertically { it / 2 } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 86.dp, start = 20.dp, end = 20.dp)
            ) {
                state.banner?.let { ExpressiveBannerPill(it, onDismiss = onDismissBanner) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DeckStage(
    state: DeckUiState,
    dpadSize: Dp,
    rockerHeight: Dp,
    compact: Boolean,
    enabled: Boolean,
    onKeyDown: (RemoteKey) -> Unit,
    onKeyUp: (RemoteKey) -> Unit,
    onSendKey: (RemoteKey, PressMode) -> Unit,
    onLaunchShortcut: (String) -> Unit,
    onOpenApps: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val activeVolume = state.deck.activeDevice?.volume
    val isMuted = activeVolume?.muted == true

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp)
    ) {
        ExpressiveDpad(
            onKeyDown = onKeyDown,
            onKeyUp = onKeyUp,
            onKeyTap = onSendKey,
            size = dpadSize,
            enabled = enabled
        )

        // Rocker Trio: VOL · centered Mute · CH (duplicate Keyboard moved to bottom toolbar)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExpressiveRocker(
                label = "VOL",
                upKey = RemoteKey.VOLUME_UP,
                downKey = RemoteKey.VOLUME_DOWN,
                onKeyDown = onKeyDown,
                onKeyUp = onKeyUp,
                onKeyTap = onSendKey,
                width = if (compact) 76.dp else 84.dp,
                height = rockerHeight,
                volumeState = activeVolume,
                enabled = enabled
            )

            FilledIconToggleButton(
                checked = isMuted,
                onCheckedChange = { onSendKey(RemoteKey.VOLUME_MUTE, PressMode.TAP) },
                enabled = enabled,
                shapes = IconButtonDefaults.toggleableShapes(),
                colors = IconButtonDefaults.filledIconToggleButtonColors(
                    containerColor = cs.surfaceContainerHigh,
                    contentColor = cs.onSurface,
                    checkedContainerColor = cs.errorContainer,
                    checkedContentColor = cs.onErrorContainer
                ),
                modifier = Modifier.size(64.dp)
            ) {
                RemoteIcon(
                    glyph = if (isMuted) RemoteGlyph.VOL_MUTE else RemoteGlyph.VOL_ON,
                    size = 24.dp,
                    contentDescription = if (isMuted) "Unmute" else "Mute"
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                ExpressiveRocker(
                    label = "CH",
                    upKey = RemoteKey.CHANNEL_UP,
                    downKey = RemoteKey.CHANNEL_DOWN,
                    onKeyDown = onKeyDown,
                    onKeyUp = onKeyUp,
                    onKeyTap = onSendKey,
                    width = if (compact) 76.dp else 84.dp,
                    height = rockerHeight,
                    enabled = enabled
                )
                if (activeVolume != null) {
                    Spacer(modifier = Modifier.width(16.dp))
                }
            }
        }

        // Quick playback row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FilledTonalButton(
                onClick = { onSendKey(RemoteKey.MEDIA_PREVIOUS, PressMode.TAP) },
                enabled = enabled,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                RemoteIcon(RemoteGlyph.PREV, size = 19.dp, contentDescription = "Previous track")
            }
            Button(
                onClick = { onSendKey(RemoteKey.MEDIA_PLAY_PAUSE, PressMode.TAP) },
                enabled = enabled,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1.4f).height(48.dp)
            ) {
                RemoteIcon(RemoteGlyph.PLAY_PAUSE, size = 22.dp, contentDescription = "Play or pause")
            }
            FilledTonalButton(
                onClick = { onSendKey(RemoteKey.MEDIA_NEXT, PressMode.TAP) },
                enabled = enabled,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                RemoteIcon(RemoteGlyph.NEXT, size = 19.dp, contentDescription = "Next track")
            }
        }

        ShortcutChipRow(
            state = state,
            onLaunchShortcut = onLaunchShortcut,
            onOpenApps = onOpenApps
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NumStage(
    state: DeckUiState,
    compact: Boolean,
    enabled: Boolean,
    onKeyDown: (RemoteKey) -> Unit,
    onKeyUp: (RemoteKey) -> Unit,
    onSendKey: (RemoteKey) -> Unit
) {
    val activeVolume = state.deck.activeDevice?.volume
    val isMuted = activeVolume?.muted == true
    val keyHeight = if (compact) 52.dp else 58.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp)
    ) {
        CompactRockerStrip(
            isMuted = isMuted,
            enabled = enabled,
            onKeyDown = onKeyDown,
            onKeyUp = onKeyUp,
            onKeyTap = onSendKey,
            onToggleMute = { onSendKey(RemoteKey.VOLUME_MUTE) }
        )

        NUM_ROWS.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                row.forEach { (label, key) ->
                    FilledTonalButton(
                        onClick = { onSendKey(key) },
                        enabled = enabled,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.weight(1f).height(keyHeight)
                    ) {
                        Text(label, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
        ) {
            FilledTonalButton(
                onClick = { onSendKey(RemoteKey.LAST_CHANNEL) },
                enabled = enabled,
                shapes = connectedActionButtonShapes(0, 2),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f).height(42.dp)
            ) {
                RemoteIcon(RemoteGlyph.LAST_CH, size = 15.dp)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Last", style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FilledTonalButton(
                onClick = { onSendKey(RemoteKey.GUIDE) },
                enabled = enabled,
                shapes = connectedActionButtonShapes(1, 2),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f).height(42.dp)
            ) {
                RemoteIcon(RemoteGlyph.GUIDE, size = 15.dp)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Guide", style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FilledTonalButton(
                onClick = { onSendKey(RemoteKey.INFO) },
                enabled = enabled,
                shapes = connectedActionButtonShapes(2, 2),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f).height(42.dp)
            ) {
                RemoteIcon(RemoteGlyph.INFO, size = 15.dp)
                Spacer(modifier = Modifier.width(6.dp))
                Text("Info", style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        if (state.showStbColorRow) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                STB_COLOR_KEYS.forEach { (tint, label, key) ->
                    Surface(
                        onClick = { onSendKey(key) },
                        enabled = enabled,
                        shape = CircleShape,
                        color = tint.copy(alpha = 0.22f),
                        modifier = Modifier
                            .weight(1f)
                            .height(32.dp)
                            .semantics { contentDescription = "$label button" }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Box(
                                modifier = Modifier
                                    .width(26.dp)
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(tint)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MediaStage(
    state: DeckUiState,
    compact: Boolean,
    enabled: Boolean,
    onKeyDown: (RemoteKey) -> Unit,
    onKeyUp: (RemoteKey) -> Unit,
    onSendKey: (RemoteKey) -> Unit,
    onLaunchShortcut: (String) -> Unit,
    onOpenApps: () -> Unit
) {
    val activeVolume = state.deck.activeDevice?.volume
    val isMuted = activeVolume?.muted == true

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 18.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 18.dp)
        ) {
            CompactRockerStrip(
                isMuted = isMuted,
                enabled = enabled,
                onKeyDown = onKeyDown,
                onKeyUp = onKeyUp,
                onKeyTap = onSendKey,
                onToggleMute = { onSendKey(RemoteKey.VOLUME_MUTE) }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = { onSendKey(RemoteKey.MEDIA_REWIND) },
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1f).height(72.dp)
                ) {
                    RemoteIcon(RemoteGlyph.REWIND, size = 24.dp, contentDescription = "Rewind")
                }
                Button(
                    onClick = { onSendKey(RemoteKey.MEDIA_PLAY_PAUSE) },
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1.35f).height(72.dp)
                ) {
                    RemoteIcon(RemoteGlyph.PLAY_PAUSE, size = 28.dp, contentDescription = "Play or pause")
                }
                FilledTonalButton(
                    onClick = { onSendKey(RemoteKey.MEDIA_FAST_FORWARD) },
                    enabled = enabled,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1f).height(72.dp)
                ) {
                    RemoteIcon(RemoteGlyph.FAST_FORWARD, size = 24.dp, contentDescription = "Fast forward")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
            ) {
                FilledTonalButton(
                    onClick = { onSendKey(RemoteKey.MEDIA_PREVIOUS) },
                    enabled = enabled,
                    shapes = connectedActionButtonShapes(0, 2),
                    modifier = Modifier.weight(1f).height(52.dp)
                ) {
                    RemoteIcon(RemoteGlyph.PREV, size = 20.dp, contentDescription = "Previous track")
                }
                FilledTonalButton(
                    onClick = { onSendKey(RemoteKey.MEDIA_STOP) },
                    enabled = enabled,
                    shapes = connectedActionButtonShapes(1, 2),
                    modifier = Modifier.weight(1f).height(52.dp)
                ) {
                    RemoteIcon(RemoteGlyph.STOP, size = 18.dp, contentDescription = "Stop")
                }
                FilledTonalButton(
                    onClick = { onSendKey(RemoteKey.MEDIA_NEXT) },
                    enabled = enabled,
                    shapes = connectedActionButtonShapes(2, 2),
                    modifier = Modifier.weight(1f).height(52.dp)
                ) {
                    RemoteIcon(RemoteGlyph.NEXT, size = 20.dp, contentDescription = "Next track")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MEDIA_EXTRAS.forEach { (glyph, desc, key) ->
                    FilledTonalIconButton(
                        onClick = { onSendKey(key) },
                        enabled = enabled,
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.weight(1f).height(52.dp)
                    ) {
                        if (glyph != null) {
                            RemoteIcon(glyph, size = 20.dp, contentDescription = desc)
                        } else {
                            Icon(Icons.Rounded.Settings, contentDescription = desc, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }

        ShortcutChipRow(
            state = state,
            onLaunchShortcut = onLaunchShortcut,
            onOpenApps = onOpenApps
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CompactRockerStrip(
    isMuted: Boolean,
    enabled: Boolean,
    onKeyDown: (RemoteKey) -> Unit,
    onKeyUp: (RemoteKey) -> Unit,
    onKeyTap: (RemoteKey) -> Unit,
    onToggleMute: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HorizontalRockerPill(
            label = "VOL",
            downKey = RemoteKey.VOLUME_DOWN,
            upKey = RemoteKey.VOLUME_UP,
            onKeyDown = onKeyDown,
            onKeyUp = onKeyUp,
            onKeyTap = onKeyTap,
            enabled = enabled,
            modifier = Modifier.weight(1f)
        )
        FilledIconToggleButton(
            checked = isMuted,
            onCheckedChange = { onToggleMute() },
            enabled = enabled,
            shapes = IconButtonDefaults.toggleableShapes(),
            colors = IconButtonDefaults.filledIconToggleButtonColors(
                containerColor = cs.surfaceContainerHigh,
                contentColor = cs.onSurface,
                checkedContainerColor = cs.errorContainer,
                checkedContentColor = cs.onErrorContainer
            ),
            modifier = Modifier.size(48.dp)
        ) {
            RemoteIcon(
                glyph = if (isMuted) RemoteGlyph.VOL_MUTE else RemoteGlyph.VOL_ON,
                size = 20.dp,
                contentDescription = if (isMuted) "Unmute" else "Mute"
            )
        }
        HorizontalRockerPill(
            label = "CH",
            downKey = RemoteKey.CHANNEL_DOWN,
            upKey = RemoteKey.CHANNEL_UP,
            onKeyDown = onKeyDown,
            onKeyUp = onKeyUp,
            onKeyTap = onKeyTap,
            enabled = enabled,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun HorizontalRockerPill(
    label: String,
    downKey: RemoteKey,
    upKey: RemoteKey,
    onKeyDown: (RemoteKey) -> Unit,
    onKeyUp: (RemoteKey) -> Unit,
    onKeyTap: (RemoteKey) -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val haptics = LocalHapticsEnabled.current
    val view = LocalView.current
    val layoutDirection = LocalLayoutDirection.current
    val curDown by rememberUpdatedState(onKeyDown)
    val curUp by rememberUpdatedState(onKeyUp)
    val curTap by rememberUpdatedState(onKeyTap)
    val curHaptics by rememberUpdatedState(haptics)
    var activeSide by remember { mutableIntStateOf(0) } // -1 = down, +1 = up

    Surface(
        shape = CircleShape,
        color = cs.surfaceContainerHigh,
        modifier = modifier
            .height(48.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clearAndSetSemantics {
                contentDescription = "$label controls"
                if (enabled) {
                    customActions = listOf(
                        CustomAccessibilityAction("$label down") { curTap(downKey); true },
                        CustomAccessibilityAction("$label up") { curTap(upKey); true }
                    )
                } else {
                    disabled()
                }
            }
            .pointerInput(enabled, layoutDirection) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val isIncrease = if (layoutDirection == LayoutDirection.Rtl) {
                        down.position.x < this.size.width / 2f
                    } else {
                        down.position.x >= this.size.width / 2f
                    }
                    val key = if (isIncrease) upKey else downKey
                    activeSide = if (isIncrease) 1 else -1
                    if (curHaptics) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    curDown(key)
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        curUp(key)
                        activeSide = 0
                    }
                }
            }
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Row(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .background(if (activeSide == -1) cs.primaryContainer else Color.Transparent),
                    contentAlignment = Alignment.CenterStart
                ) {
                    RemoteIcon(
                        glyph = RemoteGlyph.MINUS,
                        size = 16.dp,
                        strokeWidth = 2.2.dp,
                        tint = if (activeSide == -1) cs.onPrimaryContainer else cs.onSurface,
                        modifier = Modifier.padding(start = 16.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .background(if (activeSide == 1) cs.primaryContainer else Color.Transparent),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    RemoteIcon(
                        glyph = RemoteGlyph.PLUS,
                        size = 16.dp,
                        strokeWidth = 2.2.dp,
                        tint = if (activeSide == 1) cs.onPrimaryContainer else cs.onSurface,
                        modifier = Modifier.padding(end = 16.dp)
                    )
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ShortcutChipRow(
    state: DeckUiState,
    onLaunchShortcut: (String) -> Unit,
    onOpenApps: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(modifier = Modifier.width(12.dp))
        state.deck.shortcuts.forEach { shortcut ->
            key(shortcut.id) {
                FilledTonalButton(
                    onClick = { onLaunchShortcut(shortcut.id) },
                    enabled = state.activeDeviceConnected,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    modifier = Modifier.height(40.dp)
                ) {
                    Text(shortcut.label, maxLines = 1)
                }
            }
        }
        FilledTonalButton(
            onClick = onOpenApps,
            shapes = ButtonDefaults.shapes(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.height(40.dp)
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(4.dp))
            Text(if (state.deck.shortcuts.isEmpty()) "Pin Apps" else "Apps", maxLines = 1)
        }
        Spacer(modifier = Modifier.width(12.dp))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TopDeviceBar(
    state: DeckUiState,
    inputEnabled: Boolean,
    canReconnect: Boolean,
    powerMenuOpen: Boolean,
    onDeviceClick: () -> Unit,
    onReconnect: () -> Unit,
    onPowerTap: () -> Unit,
    onPowerMenuToggle: (Boolean) -> Unit,
    onWake: () -> Unit,
    onSleep: () -> Unit,
    onForcePower: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val active = state.deck.activeDevice
    val status = active?.status ?: ConnectionStatus.Disconnected
    val isBusy = status is ConnectionStatus.Connecting || status is ConnectionStatus.Reconnecting
    val dotColor = when (status) {
        is ConnectionStatus.Connected -> Color(0xFF34C77B)
        is ConnectionStatus.AwaitingAuthorization -> Color(0xFFF2A93B)
        is ConnectionStatus.Error -> cs.error
        else -> cs.outline
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            onClick = onDeviceClick,
            shape = CircleShape,
            color = cs.surfaceContainerHigh,
            tonalElevation = 2.dp,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 54.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isBusy) {
                    LoadingIndicator(modifier = Modifier.size(20.dp))
                } else {
                    StatusDot(color = dotColor, size = 9.dp)
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = active?.device?.displayName ?: "Add TV or STB",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (active == null) {
                            if (state.deck.nearby.isNotEmpty()) "${state.deck.nearby.size} nearby · tap to connect"
                            else "Tap to scan or enter IP"
                        } else {
                            DeckUiFormat.statusLabel(status)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when (status) {
                            is ConnectionStatus.AwaitingAuthorization -> cs.tertiary
                            is ConnectionStatus.Error -> cs.error
                            else -> cs.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (active != null) {
                    ProtocolBadge(text = DeckUiFormat.protocolBadge(active.device.endpoint.protocol))
                    Spacer(modifier = Modifier.width(2.dp))
                }
                val awaitingAuth = status is ConnectionStatus.AwaitingAuthorization
                val nearbyCount = state.unseenNearbyCount
                if (!awaitingAuth) {
                    BadgedBox(
                        badge = {
                            if (nearbyCount > 0) {
                                Badge()
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = if (nearbyCount > 0) {
                                "Switch device, $nearbyCount new nearby"
                            } else {
                                "Switch device"
                            },
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        // Right action slot: Reconnect when offline/error, Power otherwise (zero layout jump)
        AnimatedContent(
            targetState = canReconnect,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "topRightAction"
        ) { showReconnect ->
            if (showReconnect) {
                Surface(
                    onClick = onReconnect,
                    shape = CircleShape,
                    color = if (status is ConnectionStatus.Error) cs.errorContainer else cs.primaryContainer,
                    contentColor = if (status is ConnectionStatus.Error) cs.onErrorContainer else cs.onPrimaryContainer,
                    modifier = Modifier.size(54.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Reconnect to ${active?.device?.displayName ?: "device"}",
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
            } else {
                Box {
                    Surface(
                        shape = CircleShape,
                        color = if (inputEnabled) cs.errorContainer else cs.surfaceContainerHighest,
                        contentColor = if (inputEnabled) cs.onErrorContainer else cs.onSurfaceVariant,
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .combinedClickable(
                                enabled = inputEnabled,
                                role = Role.Button,
                                onLongClickLabel = "Power options",
                                onClick = onPowerTap,
                                onLongClick = { onPowerMenuToggle(true) }
                            )
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            RemoteIcon(
                                glyph = RemoteGlyph.POWER,
                                size = 22.dp,
                                strokeWidth = 2.2.dp,
                                contentDescription = "Power, long press for Wake or Sleep"
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = powerMenuOpen,
                        onDismissRequest = { onPowerMenuToggle(false) }
                    ) {
                        DropdownMenuItem(text = { Text("Wake") }, onClick = onWake)
                        DropdownMenuItem(text = { Text("Sleep") }, onClick = onSleep)
                        DropdownMenuItem(
                            text = { Text("Long-press Power", color = cs.error) },
                            onClick = onForcePower
                        )
                    }
                }
            }
        }
    }
}

private fun openCastSettings(context: Context) {
    val castIntent = Intent(Settings.ACTION_CAST_SETTINGS)
    try {
        context.startActivity(castIntent)
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Settings.ACTION_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            // No settings activity available on this device.
        }
    }
}
