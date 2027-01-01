package io.github.omwardhanm.adbdeck.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.omwardhanm.adbdeck.state.DeckUiFormat
import io.github.omwardhanm.adbdeck.state.DeckUiState
import io.github.omwardhanm.adbdeck.ui.components.ExpressiveConnectedToggleRow
import io.github.omwardhanm.adbdeck.ui.components.ProtocolBadge
import io.github.omwardhanm.adbdeck.ui.components.RemoteGlyph
import io.github.omwardhanm.adbdeck.ui.components.RemoteIcon
import io.github.omwardhanm.adbdeck.ui.components.StatusDot
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceState
import com.adbdeck.core.model.DiscoveredEndpoint

private enum class ProtocolChoice(val label: String, val protocol: DeviceProtocol?) {
    AUTO("Auto", null),
    ADB("ADB", DeviceProtocol.ADB_TCP),
    ATV("ATV", DeviceProtocol.ATV_V2),
    TLS("TLS", DeviceProtocol.ADB_TLS)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DeviceBaySheet(
    state: DeckUiState,
    onDismiss: () -> Unit,
    onSelectDevice: (DeviceId) -> Unit,
    onDisconnectDevice: (DeviceId) -> Unit,
    onReconnectDevice: (DeviceId) -> Unit,
    onRenameDevice: (DeviceId, String) -> Unit,
    onRemoveDevice: (DeviceId) -> Unit,
    onOpenPairing: (DeviceId) -> Unit,
    onAdoptDiscovered: (DiscoveredEndpoint) -> Unit,
    onAddManualDevice: (String, String?, DeviceProtocol?, String?, (Result<Unit>) -> Unit) -> Unit,
    onScanDevices: () -> Unit,
    onCancelScan: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    val scrollState = rememberScrollState()

    var showAddForm by remember { mutableStateOf(state.deck.devices.isEmpty()) }
    var userToggledAddForm by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var endpointInput by remember { mutableStateOf("") }
    var nameInput by remember { mutableStateOf("") }
    var pairingPortInput by remember { mutableStateOf("") }
    var protocolChoice by remember { mutableStateOf(ProtocolChoice.AUTO) }
    var addError by remember { mutableStateOf<String?>(null) }

    var renameTarget by remember { mutableStateOf<DeviceState?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var removeTarget by remember { mutableStateOf<DeviceState?>(null) }

    LaunchedEffect(showAddForm, userToggledAddForm) {
        if (showAddForm && userToggledAddForm) {
            scrollState.animateScrollTo(scrollState.maxValue)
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
                .verticalScroll(scrollState)
                .animateContentSize(animationSpec = MaterialTheme.motionScheme.fastSpatialSpec())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Devices",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = { if (state.deck.scan.isScanning) onCancelScan() else onScanDevices() },
                    shapes = ButtonDefaults.shapes()
                ) {
                    RemoteIcon(RemoteGlyph.SCAN, size = 16.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.deck.scan.isScanning) "Stop" else "Scan")
                }
            }

            // Expressive Wavy Subnet Scan Progress
            AnimatedVisibility(visible = state.deck.scan.isScanning) {
                val scan = state.deck.scan
                val progress = if (scan.total > 0) (scan.scanned.toFloat() / scan.total.toFloat()).coerceIn(0f, 1f) else 0f
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            text = "Scanning ${scan.subnetPrefix ?: "LAN"}.x",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant
                        )
                        Text(
                            text = "${scan.scanned}/${scan.total}",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary
                        )
                    }
                    LinearWavyProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (state.deck.devices.isNotEmpty()) {
                SheetSectionHeader("SAVED")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.deck.devices.forEach { devState ->
                        key(devState.device.id) {
                            SavedDeviceCard(
                                devState = devState,
                                onSelect = {
                                    when {
                                        devState.status is ConnectionStatus.AwaitingAuthorization -> {
                                            onOpenPairing(devState.device.id)
                                        }
                                        devState.isActive &&
                                            devState.status !is ConnectionStatus.Connected &&
                                            devState.status !is ConnectionStatus.Connecting &&
                                            devState.status !is ConnectionStatus.Reconnecting -> {
                                            onReconnectDevice(devState.device.id)
                                        }
                                        else -> {
                                            onSelectDevice(devState.device.id)
                                            onDismiss()
                                        }
                                    }
                                },
                                onToggleConnect = {
                                    when (devState.status) {
                                        is ConnectionStatus.Connected,
                                        is ConnectionStatus.Connecting,
                                        is ConnectionStatus.Reconnecting -> onDisconnectDevice(devState.device.id)
                                        is ConnectionStatus.AwaitingAuthorization -> onOpenPairing(devState.device.id)
                                        else -> onReconnectDevice(devState.device.id)
                                    }
                                },
                                onRename = {
                                    renameDraft = devState.device.customName ?: devState.device.friendlyName
                                    renameTarget = devState
                                },
                                onRemove = { removeTarget = devState }
                            )
                        }
                    }
                }
            }

            if (state.deck.nearby.isNotEmpty()) {
                SheetSectionHeader("NEARBY")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.deck.nearby.forEach { ep ->
                        key(DeckUiFormat.nearbyKey(ep)) {
                            Surface(
                                onClick = { onAdoptDiscovered(ep) },
                                shape = RoundedCornerShape(20.dp),
                                color = cs.surfaceContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    StatusDot(color = Color(0xFFF2A93B), size = 8.dp)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = ep.displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = buildString {
                                                append("${ep.host}:${ep.port}")
                                                ep.pairingPort?.let { append(" · pair:$it") }
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onSurfaceVariant
                                        )
                                    }
                                    ProtocolBadge(text = DeckUiFormat.protocolBadge(ep.protocol))
                                    Icon(Icons.Rounded.Add, contentDescription = "Add", tint = cs.primary)
                                }
                            }
                        }
                    }
                }
            } else if (state.deck.devices.isEmpty() && !state.deck.scan.isScanning) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = cs.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No devices found. Tap Scan or add by IP below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }

            // Manual Add Toggle & Form (uses parent animateContentSize for zero jank)
            FilledTonalButton(
                onClick = {
                    userToggledAddForm = true
                    showAddForm = !showAddForm
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth()
            ) {
                RemoteIcon(
                    glyph = if (showAddForm) RemoteGlyph.MINUS else RemoteGlyph.PLUS,
                    size = 16.dp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (showAddForm) "Hide manual entry" else "Add by IP & port")
            }

            if (showAddForm) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = cs.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        ExpressiveConnectedToggleRow(
                            options = ProtocolChoice.entries,
                            selected = protocolChoice,
                            labelOf = { it.label },
                            onSelect = {
                                protocolChoice = it
                                addError = null
                                if (it != ProtocolChoice.TLS && it != ProtocolChoice.ATV) {
                                    pairingPortInput = ""
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = endpointInput,
                            onValueChange = { endpointInput = it; addError = null },
                            label = { Text("IP & port") },
                            placeholder = {
                                Text(
                                    when (protocolChoice) {
                                        ProtocolChoice.ATV -> "192.168.1.20:6466"
                                        ProtocolChoice.TLS -> "192.168.1.20:41235"
                                        else -> "192.168.1.20:5555"
                                    },
                                    fontFamily = FontFamily.Monospace
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = nameInput,
                            onValueChange = { nameInput = it },
                            label = { Text("Name") },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (protocolChoice == ProtocolChoice.TLS || protocolChoice == ProtocolChoice.ATV) {
                            OutlinedTextField(
                                value = pairingPortInput,
                                onValueChange = { pairingPortInput = it.filter(Char::isDigit).take(5); addError = null },
                                label = { Text("Pairing port") },
                                placeholder = if (protocolChoice == ProtocolChoice.ATV) {
                                    { Text("6467", fontFamily = FontFamily.Monospace) }
                                } else null,
                                singleLine = true,
                                shape = RoundedCornerShape(16.dp),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (addError != null) {
                            Text(
                                text = addError.orEmpty(),
                                color = cs.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Button(
                            onClick = {
                                if (adding) return@Button
                                adding = true
                                val effectivePairingPort = if (protocolChoice == ProtocolChoice.TLS || protocolChoice == ProtocolChoice.ATV) {
                                    pairingPortInput
                                } else {
                                    ""
                                }
                                onAddManualDevice(
                                    endpointInput,
                                    nameInput,
                                    protocolChoice.protocol,
                                    effectivePairingPort
                                ) { res ->
                                    adding = false
                                    res.onFailure { addError = it.message ?: "Invalid endpoint" }
                                }
                            },
                            enabled = !adding,
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (adding) "Adding…" else "Add & Connect")
                        }
                    }
                }
            }
        }
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename device") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = { Text("Custom alias") },
                    placeholder = { Text("Leave blank to reset") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onRenameDevice(target.device.id, renameDraft)
                    renameTarget = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    removeTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { removeTarget = null },
            title = { Text("Remove ${target.device.displayName}?") },
            text = {
                Text("Remove this saved device? You can add it again anytime.")
            },
            confirmButton = {
                TextButton(onClick = {
                    onRemoveDevice(target.device.id)
                    removeTarget = null
                }) {
                    Text("Remove", color = cs.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { removeTarget = null }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SavedDeviceCard(
    devState: DeviceState,
    onSelect: () -> Unit,
    onToggleConnect: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val status = devState.status
    val isConnected = status is ConnectionStatus.Connected
    val dotColor = when (status) {
        is ConnectionStatus.Connected -> Color(0xFF34C77B)
        is ConnectionStatus.AwaitingAuthorization,
        is ConnectionStatus.Connecting,
        is ConnectionStatus.Reconnecting -> Color(0xFFF2A93B)
        is ConnectionStatus.Error -> cs.error
        ConnectionStatus.Disconnected -> cs.outline
    }
    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(22.dp),
        color = if (devState.isActive) cs.secondaryContainer else cs.surfaceContainer,
        contentColor = if (devState.isActive) cs.onSecondaryContainer else cs.onSurface,
        border = if (devState.isActive) BorderStroke(1.5.dp, cs.primary) else null,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                StatusDot(color = dotColor, size = 9.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = devState.device.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (devState.isActive) {
                            ProtocolBadge(
                                text = "Active",
                                containerColor = cs.primary.copy(alpha = 0.16f),
                                contentColor = cs.primary
                            )
                        }
                    }
                    Text(
                        text = "${devState.device.endpoint.host}:${devState.device.endpoint.port} · ${DeckUiFormat.statusLabel(status)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (devState.isActive) cs.onSecondaryContainer.copy(alpha = 0.8f) else cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                ProtocolBadge(
                    text = DeckUiFormat.protocolBadge(devState.device.endpoint.protocol),
                    containerColor = cs.surfaceContainerHighest,
                    contentColor = cs.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when (status) {
                    is ConnectionStatus.Connected,
                    is ConnectionStatus.Connecting,
                    is ConnectionStatus.Reconnecting -> {
                        OutlinedButton(
                            onClick = onToggleConnect,
                            shapes = ButtonDefaults.shapes(),
                            border = BorderStroke(1.dp, if (devState.isActive) cs.outline else cs.outlineVariant),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = if (devState.isActive) cs.onSecondaryContainer else cs.onSurface
                            )
                        ) {
                            Text(if (isConnected) "Disconnect" else "Cancel")
                        }
                    }
                    is ConnectionStatus.AwaitingAuthorization -> {
                        Button(
                            onClick = onToggleConnect,
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text("Pair")
                        }
                    }
                    else -> {
                        Button(
                            onClick = onToggleConnect,
                            shapes = ButtonDefaults.shapes()
                        ) {
                            Text("Reconnect")
                        }
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                FilledTonalIconButton(
                    onClick = onRename,
                    shapes = IconButtonDefaults.shapes(),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = Color.Transparent,
                        contentColor = if (devState.isActive) cs.onSecondaryContainer else cs.onSurfaceVariant
                    ),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Rename ${devState.device.displayName}", modifier = Modifier.size(18.dp))
                }
                FilledTonalIconButton(
                    onClick = onRemove,
                    shapes = IconButtonDefaults.shapes(),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = Color.Transparent,
                        contentColor = cs.error.copy(alpha = 0.88f)
                    ),
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Remove ${devState.device.displayName}", modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
fun SheetSectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}
