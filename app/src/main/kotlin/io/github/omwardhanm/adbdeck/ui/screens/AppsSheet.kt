package io.github.omwardhanm.adbdeck.ui.screens

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.omwardhanm.adbdeck.state.DeckUiFormat
import io.github.omwardhanm.adbdeck.state.DeckUiState
import io.github.omwardhanm.adbdeck.ui.components.ExpressiveBannerPill
import io.github.omwardhanm.adbdeck.ui.components.RemoteGlyph
import io.github.omwardhanm.adbdeck.ui.components.RemoteIcon
import com.adbdeck.core.model.LaunchTarget

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalLayoutApi::class)
@Composable
fun AppsSheet(
    state: DeckUiState,
    onDismiss: () -> Unit,
    onRefreshApps: () -> Unit,
    onClearBackgroundApps: () -> Unit,
    onSearchChange: (String) -> Unit,
    onLaunchApp: (LaunchTarget) -> Unit,
    onLaunchShortcut: (String) -> Unit,
    onTogglePin: (label: String, packageName: String, activityName: String?) -> Unit,
    onMoveShortcut: (String, Int) -> Unit,
    onRemoveShortcut: (String) -> Unit,
    onReconnectActive: () -> Unit,
    onDismissBanner: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    var editingPinned by remember { mutableStateOf(false) }

    LaunchedEffect(state.deck.shortcuts.isEmpty()) {
        if (state.deck.shortcuts.isEmpty()) editingPinned = false
    }

    val pinnedKeys = remember(state.deck.shortcuts) {
        state.deck.shortcuts
            .mapNotNull { sc ->
                val t = sc.target as? LaunchTarget.Package ?: return@mapNotNull null
                "${t.packageName}/${t.activityName.orEmpty()}"
            }
            .toSet()
    }

    val filteredApps = remember(state.apps.items, state.apps.query) {
        val q = state.apps.query.trim().lowercase()
        if (q.isEmpty()) state.apps.items
        else state.apps.items.filter { app ->
            (app.label?.lowercase()?.contains(q) == true) ||
                app.packageName.lowercase().contains(q)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Apps & Shortcuts",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.weight(1f)
                    )
                    if (state.supportsAdbShell) {
                        FilledTonalIconButton(
                            onClick = onClearBackgroundApps,
                            enabled = state.activeDeviceConnected && !state.apps.clearing,
                            shapes = IconButtonDefaults.shapes(),
                            modifier = Modifier.size(48.dp)
                        ) {
                            if (state.apps.clearing) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                RemoteIcon(
                                    glyph = RemoteGlyph.CLEAR_ALL,
                                    size = 20.dp,
                                    contentDescription = "Clear background apps"
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    FilledTonalIconButton(
                        onClick = onRefreshApps,
                        enabled = !state.apps.loading,
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh apps")
                    }
                }
            }

            if (state.deck.shortcuts.isNotEmpty()) {
                item(key = "pinned_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SheetSectionHeader("PINNED", modifier = Modifier.weight(1f))
                        TextButton(onClick = { editingPinned = !editingPinned }) {
                            Text(if (editingPinned) "Done" else "Edit")
                        }
                    }
                }

                if (!editingPinned) {
                    item(key = "pinned_chips") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)
                        ) {
                            state.deck.shortcuts.forEach { shortcut ->
                                key(shortcut.id) {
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
                        }
                    }
                } else {
                    itemsIndexed(
                        items = state.deck.shortcuts,
                        key = { _, sc -> "edit:${sc.id}" }
                    ) { idx, shortcut ->
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = cs.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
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
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Move ${shortcut.label} up", modifier = Modifier.size(20.dp))
                                    }
                                } else {
                                    Spacer(modifier = Modifier.size(48.dp))
                                }
                                if (idx < state.deck.shortcuts.lastIndex) {
                                    IconButton(
                                        onClick = { onMoveShortcut(shortcut.id, 1) },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Move ${shortcut.label} down", modifier = Modifier.size(20.dp))
                                    }
                                } else {
                                    Spacer(modifier = Modifier.size(48.dp))
                                }
                                IconButton(
                                    onClick = { onRemoveShortcut(shortcut.id) },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Unpin ${shortcut.label}", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }

            item(key = "installed_header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(modifier = Modifier.height(4.dp))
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
                }
            }

            if (!state.activeDeviceConnected) {
                item(key = "disconnected_banner") {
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
            }

            when {
                state.apps.loading -> {
                    item(key = "loading") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            LoadingIndicator(modifier = Modifier.size(48.dp))
                        }
                    }
                }
                state.apps.error != null && state.activeDeviceConnected -> {
                    item(key = "error") {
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
                }
                filteredApps.isEmpty() && state.activeDeviceConnected -> {
                    item(key = "empty") {
                        Text(
                            text = "No matching apps found.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                    }
                }
                else -> {
                    items(
                        items = filteredApps,
                        key = { app -> "${app.packageName}/${app.activityName.orEmpty()}" }
                    ) { app ->
                        val label = app.label?.takeIf { it.isNotBlank() }
                            ?: app.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
                        val pinKey = "${app.packageName}/${app.activityName.orEmpty()}"
                        val isPinned = pinKey in pinnedKeys
                        Surface(
                            onClick = {
                                onLaunchApp(LaunchTarget.Package(app.packageName, app.activityName))
                                onDismiss()
                            },
                            enabled = state.activeDeviceConnected,
                            shape = RoundedCornerShape(18.dp),
                            color = cs.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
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
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    RemoteIcon(
                                        glyph = if (isPinned) RemoteGlyph.PIN_FILLED else RemoteGlyph.PIN,
                                        size = 18.dp,
                                        contentDescription = if (isPinned) "Unpin $label" else "Pin $label"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
            androidx.compose.animation.AnimatedVisibility(
                visible = state.banner != null,
                enter = slideInVertically { it / 2 } + fadeIn(),
                exit = slideOutVertically { it / 2 } + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 20.dp, start = 20.dp, end = 20.dp)
            ) {
                state.banner?.let { ExpressiveBannerPill(it, onDismiss = onDismissBanner) }
            }
        }
    }
}
