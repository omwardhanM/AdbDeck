package io.github.omwardhanm.adbdeck.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.omwardhanm.adbdeck.state.DeckUiFormat
import io.github.omwardhanm.adbdeck.state.PairingSheetState
import com.adbdeck.core.model.PairingChallenge
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PairingSheet(
    pairing: PairingSheetState,
    onSubmit: (code: String, pairingPort: String?) -> Unit,
    onCancel: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    var code by remember(pairing.deviceId, pairing.challenge) { mutableStateOf("") }
    var portInput by remember(pairing.deviceId, pairing.challenge) {
        mutableStateOf((pairing.challenge as? PairingChallenge.EnterWirelessPin)?.pairingPort?.toString().orEmpty())
    }
    val focusRequester = remember { FocusRequester() }
    val portFocusRequester = remember { FocusRequester() }

    LaunchedEffect(pairing.deviceId, pairing.challenge) {
        if (pairing.challenge !is PairingChallenge.ConfirmOnDevice) {
            delay(120L)
            runCatching { focusRequester.requestFocus() }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onCancel,
        sheetState = sheetState,
        containerColor = cs.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Pair ${pairing.deviceName}",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center
            )

            when (val challenge = pairing.challenge) {
                PairingChallenge.ConfirmOnDevice -> {
                    LoadingIndicator(modifier = Modifier.size(64.dp))
                    Text(
                        text = "Approve \"Allow USB debugging?\" on your TV or STB screen.\nTick \"Always allow\" so it reconnects silently.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }

                is PairingChallenge.EnterHexCode -> {
                    Text(
                        text = "Enter the ${challenge.length}-character hex code shown on your TV.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    ExpressiveCodeSlots(
                        resetKey = pairing.deviceId to challenge,
                        code = code,
                        length = challenge.length,
                        focusRequester = focusRequester,
                        fieldLabel = "Hex pairing code",
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Done
                        ),
                        sanitizer = { DeckUiFormat.sanitizeHexCode(it, challenge.length) },
                        onValueChange = { code = it },
                        onDone = { onSubmit(code, null) }
                    )
                }

                is PairingChallenge.EnterWirelessPin -> {
                    Text(
                        text = "Open Wireless debugging → Pair device with pairing code, then enter the ${challenge.length}-digit PIN and pairing port.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    ExpressiveCodeSlots(
                        resetKey = pairing.deviceId to challenge,
                        code = code,
                        length = challenge.length,
                        focusRequester = focusRequester,
                        fieldLabel = "Wireless pairing PIN",
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Next
                        ),
                        sanitizer = { DeckUiFormat.sanitizeNumericPin(it, challenge.length) },
                        onValueChange = { code = it },
                        onDone = { runCatching { portFocusRequester.requestFocus() } }
                    )
                    OutlinedTextField(
                        value = portInput,
                        onValueChange = { portInput = it.filter(Char::isDigit).take(5) },
                        label = { Text("Pairing port") },
                        placeholder = { Text("37891", fontFamily = FontFamily.Monospace) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(onDone = { onSubmit(code, portInput) }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(portFocusRequester)
                    )
                }
            }

            if (pairing.errorMessage != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = pairing.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onErrorContainer,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text("Cancel")
                }
                if (pairing.challenge !is PairingChallenge.ConfirmOnDevice) {
                    Button(
                        onClick = { onSubmit(code, portInput.ifBlank { null }) },
                        enabled = !pairing.busy,
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.weight(1.3f).height(48.dp)
                    ) {
                        Text(if (pairing.busy) "Pairing…" else "Pair")
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpressiveCodeSlots(
    resetKey: Any,
    code: String,
    length: Int,
    focusRequester: FocusRequester,
    fieldLabel: String,
    keyboardOptions: KeyboardOptions,
    sanitizer: (String) -> String,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    key(resetKey) {
        val textState = rememberTextFieldState(initialText = code)

        LaunchedEffect(code) {
            if (textState.text.toString() != code) {
                textState.edit { replace(0, this.length, code) }
            }
        }
        LaunchedEffect(textState) {
            snapshotFlow { textState.text.toString() }.collect { current ->
                onValueChange(current)
            }
        }

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            BasicTextField(
                state = textState,
                lineLimits = TextFieldLineLimits.SingleLine,
                inputTransformation = InputTransformation {
                    val filtered = sanitizer(asCharSequence().toString())
                    if (filtered != asCharSequence().toString()) {
                        replace(0, this.length, filtered)
                    }
                },
                textStyle = TextStyle(color = Color.Transparent, fontSize = 1.sp),
                cursorBrush = SolidColor(Color.Transparent),
                keyboardOptions = keyboardOptions,
                onKeyboardAction = { onDone() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .focusRequester(focusRequester)
                    .semantics { contentDescription = fieldLabel }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (i in 0 until length) {
                    val ch = code.getOrNull(i)?.toString().orEmpty()
                    val active = i == code.length
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (ch.isNotEmpty()) cs.primaryContainer else cs.surfaceContainerHighest,
                        border = if (active) BorderStroke(2.dp, cs.primary) else null,
                        modifier = Modifier.weight(1f).height(58.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = ch,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                color = if (ch.isNotEmpty()) cs.onPrimaryContainer else cs.onSurface
                            )
                        }
                    }
                }
            }
        }
    }
}
