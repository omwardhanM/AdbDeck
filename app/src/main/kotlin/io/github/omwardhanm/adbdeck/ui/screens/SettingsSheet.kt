package io.github.omwardhanm.adbdeck.ui.screens

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import io.github.omwardhanm.adbdeck.BuildConfig
import io.github.omwardhanm.adbdeck.state.DeckUiFormat
import io.github.omwardhanm.adbdeck.state.DeckUiState
import io.github.omwardhanm.adbdeck.state.ThemeMode
import io.github.omwardhanm.adbdeck.ui.components.ExpressiveConnectedToggleRow
import io.github.omwardhanm.adbdeck.ui.components.ProtocolBadge
import io.github.omwardhanm.adbdeck.ui.components.RemoteGlyph
import io.github.omwardhanm.adbdeck.ui.components.RemoteIcon

private const val DEVELOPER_URL = "https://omwardhan.pages.dev"
private const val GITHUB_REPO_URL = "https://github.com/omwardhanM/AdbDeck"
private const val FEEDBACK_URL = "https://github.com/omwardhanM/AdbDeck/issues/new"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsSheet(
    state: DeckUiState,
    onDismiss: () -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onDynamicColorChange: (Boolean) -> Unit,
    onHapticsChange: (Boolean) -> Unit,
    onKeepRunningInBackgroundChange: (Boolean) -> Unit,
    onRefreshPowerState: () -> Unit,
    onCheckForUpdates: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    val uriHandler = LocalUriHandler.current
    val active = state.deck.activeDevice

    fun openUrl(url: String) {
        try {
            uriHandler.openUri(url)
        } catch (_: Exception) {
            // No browser activity available on this device.
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(text = "Settings", style = MaterialTheme.typography.headlineSmall)

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetSectionHeader("APPEARANCE")
                ExpressiveConnectedToggleRow(
                    options = ThemeMode.entries,
                    selected = state.themeMode,
                    labelOf = { it.label },
                    onSelect = onThemeModeChange,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Surface(
                shape = RoundedCornerShape(22.dp),
                color = cs.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        SettingSwitchRow(
                            title = "Dynamic Color",
                            subtitle = "Match system wallpaper palette",
                            checked = state.dynamicColor,
                            onCheckedChange = onDynamicColorChange
                        )
                    }
                    SettingSwitchRow(
                        title = "Tactile Haptics",
                        subtitle = "Subtle tick feedback on key presses",
                        checked = state.hapticsEnabled,
                        onCheckedChange = onHapticsChange
                    )
                    HorizontalDivider(
                        color = cs.outlineVariant.copy(alpha = 0.45f),
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                    SettingSwitchRow(
                        title = "Keep running in background",
                        subtitle = "Stay connected when switching apps",
                        checked = state.keepRunningInBackground,
                        onCheckedChange = onKeepRunningInBackgroundChange
                    )
                }
            }

            if (active != null) {
                val dev = active.device
                val caps = dev.capabilities
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        SheetSectionHeader("ACTIVE DEVICE", modifier = Modifier.weight(1f))
                        if (state.activeDeviceConnected) {
                            FilledTonalIconButton(
                                onClick = onRefreshPowerState,
                                shapes = IconButtonDefaults.shapes(),
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh power state", modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = cs.surfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DiagLine("Name", dev.displayName)
                            DiagLine("Protocol", DeckUiFormat.protocolDescription(dev.endpoint.protocol))
                            DiagLine("Profile", DeckUiFormat.profileLabel(dev.profile))
                            dev.model?.takeIf { it != dev.displayName }?.let { DiagLine("Model", it) }
                            dev.sdkInt?.let { DiagLine("Android API", it.toString()) }
                            DiagLine("Endpoint", "${dev.endpoint.host}:${dev.endpoint.port}")
                            DiagLine("Power", DeckUiFormat.powerLabel(active.powerState))
                            val badges = remember(caps) {
                                DeckUiFormat.capabilityBadges(
                                    shellV2 = caps.shellV2,
                                    cmdInput = caps.cmdInput,
                                    multiKey = caps.multiKeyEvent,
                                    volumeFeedback = caps.supportsVolumeFeedback,
                                    nativeLongPress = caps.supportsNativeLongPress
                                )
                            }
                            if (badges.isNotEmpty()) {
                                HorizontalDivider(
                                    color = cs.outlineVariant.copy(alpha = 0.5f),
                                    modifier = Modifier.padding(vertical = 2.dp)
                                )
                                Text(
                                    text = "Capabilities",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    badges.forEach { badge ->
                                        ProtocolBadge(
                                            text = badge,
                                            containerColor = cs.tertiaryContainer,
                                            contentColor = cs.onTertiaryContainer,
                                            uppercase = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ── About Card ───────────────────────────────────────────────────
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = cs.surfaceContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "AdbDeck",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f)
                        )
                        ProtocolBadge(
                            text = "v${BuildConfig.VERSION_NAME}",
                            containerColor = cs.primaryContainer,
                            contentColor = cs.onPrimaryContainer,
                            uppercase = false
                        )
                    }

                    Text(
                        text = "Local Wi-Fi remote for Android TVs & STBs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant
                    )

                    val credit = buildAnnotatedString {
                        append("Developed by ")
                        withLink(
                            LinkAnnotation.Url(
                                url = DEVELOPER_URL,
                                styles = TextLinkStyles(
                                    style = SpanStyle(
                                        color = cs.primary,
                                        fontWeight = FontWeight.SemiBold,
                                        textDecoration = TextDecoration.Underline
                                    )
                                ),
                                linkInteractionListener = { openUrl(DEVELOPER_URL) }
                            )
                        ) {
                            append("Omwardhan Mishra")
                        }
                    }
                    Text(
                        text = credit,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface
                    )

                    val update = state.update
                    if (update.available != null) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = cs.primaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Update ${update.available.tagName} available",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = cs.onPrimaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = update.available.assetLabel?.let { "APK · $it" } ?: "Release page",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onPrimaryContainer.copy(alpha = 0.8f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Button(
                                    onClick = { openUrl(update.available.downloadUrl) },
                                    shapes = ButtonDefaults.shapes(),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                ) {
                                    RemoteIcon(RemoteGlyph.DOWNLOAD, size = 15.dp)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Download", maxLines = 1)
                                }
                            }
                        }
                    }
                    if (update.statusMessage != null) {
                        Text(
                            text = update.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                    }

                    val buttonPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    FilledTonalButton(
                        onClick = onCheckForUpdates,
                        enabled = !update.checking,
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = buttonPadding,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (update.checking) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (update.checking) "Checking…" else "Check for updates",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { openUrl(GITHUB_REPO_URL) },
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = buttonPadding,
                            modifier = Modifier.weight(1f)
                        ) {
                            RemoteIcon(RemoteGlyph.CODE, size = 16.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("GitHub", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = { openUrl(FEEDBACK_URL) },
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = buttonPadding,
                            modifier = Modifier.weight(1f)
                        ) {
                            RemoteIcon(RemoteGlyph.FEEDBACK, size = 16.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Feedback", maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 8.dp)
            .alpha(if (enabled) 1f else 0.5f),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun DiagLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}
