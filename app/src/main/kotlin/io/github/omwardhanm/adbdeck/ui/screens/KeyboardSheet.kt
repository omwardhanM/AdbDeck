package io.github.omwardhanm.adbdeck.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.omwardhanm.adbdeck.ui.components.connectedActionButtonShapes
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.RemoteKey
import kotlinx.coroutines.delay

private val QUICK_KEYS = listOf(
    "Del" to RemoteKey.DEL,
    "Space" to RemoteKey.SPACE,
    "Tab" to RemoteKey.TAB,
    "Esc" to RemoteKey.ESCAPE,
    "Enter" to RemoteKey.ENTER
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun KeyboardSheet(
    textSkipWarning: String?,
    onDismiss: () -> Unit,
    onSendText: (String, Boolean, (Boolean) -> Unit) -> Unit,
    onSendKey: (RemoteKey, PressMode) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }

    fun submitDraft(submit: Boolean) {
        if (draft.isEmpty() || sending) return
        val toSend = draft
        sending = true
        onSendText(toSend, submit) { ok ->
            sending = false
            if (ok && draft == toSend) draft = ""
        }
    }

    LaunchedEffect(Unit) {
        delay(120L)
        runCatching { focusRequester.requestFocus() }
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
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(text = "Keyboard Input", style = MaterialTheme.typography.headlineSmall)

            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                placeholder = { Text("Type text to send to TV…") },
                singleLine = true,
                shape = RoundedCornerShape(18.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = { submitDraft(submit = true) }
                ),
                trailingIcon = if (draft.isNotEmpty()) {
                    {
                        IconButton(onClick = { draft = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear")
                        }
                    }
                } else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
            )

            if (textSkipWarning != null) {
                Text(
                    text = textSkipWarning,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.tertiary
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = { submitDraft(submit = false) },
                    enabled = draft.isNotEmpty() && !sending,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text("Send")
                }
                Button(
                    onClick = { submitDraft(submit = true) },
                    enabled = draft.isNotEmpty() && !sending,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1.3f).height(48.dp)
                ) {
                    Text("Send + Enter")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
            ) {
                QUICK_KEYS.forEachIndexed { idx, (label, key) ->
                    FilledTonalButton(
                        onClick = { onSendKey(key, PressMode.TAP) },
                        shapes = connectedActionButtonShapes(idx, QUICK_KEYS.lastIndex),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        modifier = Modifier.weight(1f).height(40.dp)
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
