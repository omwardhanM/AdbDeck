package io.github.omwardhanm.adbdeck.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.omwardhanm.adbdeck.state.DeckUiFormat
import io.github.omwardhanm.adbdeck.state.DeckUiState
import io.github.omwardhanm.adbdeck.ui.components.RemoteGlyph
import io.github.omwardhanm.adbdeck.ui.components.RemoteIcon
import com.adbdeck.core.model.LaunchTarget

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun AppsSheet(
    state: DeckUiState,
    onDismiss: () -> Unit,
    onRefreshApps: () -> Unit,
    onSearchChange: (String) -> Unit,
    onLaunchApp: (LaunchTarget) -> Unit,
    onLaunchShortcut: (String) -> Unit,
    onTogglePin: (label: String, packageName: String, activityName: String?) -> Unit,
    onMoveShortcut: (String, Int) -> Unit,
    onRemoveShortcut: (String) -> Unit,
    onReconnectActive: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    var editingPinned by remember { mutableStateOf(false) }
    val pinnedPackages = state.deck.shortcuts
        .mapNotNull { (it.target as? LaunchTarget.Package)?.packageName }
        .toSet()

    val filteredApps = state.apps.items.filter { app ->
        val q = state.apps.query.trim().lowercase()
        q.isEmpty() ||
            (app.label?.lowercase()?.contains(q) == true) ||
            app.packageName.lowercase().contains(q)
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
                .animateContentSize(animationSpec = MaterialTheme.motionScheme.fastSpatialSpec())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Apps & Shortcuts",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalIconButton(onClick = onRefreshApps, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh apps")
                }
            }

            if (state.deck.shortcuts.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SheetSectionHeader("PINNED", modifier = Modifier.weight(1f))
                    TextButton(onClick = { editingPinned = !editingPinned }) {
                        Text(if (editingPinned) "Done" else "Edit")
                    }
                }

                if (!editingPinned) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        state.deck.shortcuts.forEach { shortcut ->
                            Surface(
                                onClick = { onLaunchShortcut(shortcut.id); onDismiss() },
                                enabled = state.activeDeviceConnected,
                                shape = CircleShape,
                                color = cs.surfaceContainerHigh
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    RemoteIcon(RemoteGlyph.PIN_FILLED, tint = cs.primary, size = 14.dp)
                                    Text(
                                        text = shortcut.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        state.deck.shortcuts.forEachIndexed { idx, shortcut ->
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = cs.surfaceContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RemoteIcon(RemoteGlyph.PIN_FILLED, tint = cs.primary, size = 16.dp)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = shortcut.label,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (idx > 0) {
                                        IconButton(
                                            onClick = { onMoveShortcut(shortcut.id, -1) },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Move ${shortcut.label} up", modifier = Modifier.size(18.dp))
                                        }
                                    } else {
                                        Spacer(modifier = Modifier.size(32.dp))
                                    }
                                    if (idx < state.deck.shortcuts.lastIndex) {
                                        IconButton(
                                            onClick = { onMoveShortcut(shortcut.id, 1) },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Move ${shortcut.label} down", modifier = Modifier.size(18.dp))
                                        }
                                    } else {
                                        Spacer(modifier = Modifier.size(32.dp))
                                    }
                                    IconButton(
                                        onClick = { onRemoveShortcut(shortcut.id) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Unpin ${shortcut.label}", modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SheetSectionHeader("INSTALLED APPS")
            OutlinedTextField(
                value = state.apps.query,
                onValueChange = onSearchChange,
                placeholder = { Text("Search apps…") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = if (state.apps.query.isNotEmpty()) {
                    {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                } else null,
                singleLine = true,
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth()
            )

            when {
                state.apps.loading -> {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                        LoadingIndicator(modifier = Modifier.size(48.dp))
                    }
                }
                !state.activeDeviceConnected && state.apps.items.isEmpty() -> {
                    val activeName = state.deck.activeDevice?.device?.displayName
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = cs.surfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = DeckUiFormat.appsDisconnectedMessage(activeName),
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSurfaceVariant
                            )
                            if (state.deck.activeDeviceId != null) {
                                FilledTonalButton(
                                    onClick = onReconnectActive,
                                    shapes = ButtonDefaults.shapes()
                                ) {
                                    Text("Reconnect")
                                }
                            }
                        }
                    }
                }
                state.apps.error != null -> {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = cs.surfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = state.apps.error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
                filteredApps.isEmpty() -> {
                    Text(
                        text = "No matching apps found.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        filteredApps.forEach { app ->
                            val label = app.label?.takeIf { it.isNotBlank() }
                                ?: app.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
                            val isPinned = app.packageName in pinnedPackages
                            Surface(
                                onClick = {
                                    onLaunchApp(LaunchTarget.Package(app.packageName, app.activityName))
                                    onDismiss()
                                },
                                shape = RoundedCornerShape(18.dp),
                                color = cs.surfaceContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = app.packageName,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    FilledIconToggleButton(
                                        checked = isPinned,
                                        onCheckedChange = { onTogglePin(label, app.packageName, app.activityName) },
                                        shapes = IconButtonDefaults.toggleableShapes(),
                                        modifier = Modifier.size(38.dp)
                                    ) {
                                        RemoteIcon(
                                            glyph = if (isPinned) RemoteGlyph.PIN_FILLED else RemoteGlyph.PIN,
                                            size = 16.dp,
                                            contentDescription = if (isPinned) "Unpin $label" else "Pin $label"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
