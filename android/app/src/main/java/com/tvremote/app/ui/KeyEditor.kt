package com.tvremote.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvremote.core.Controller
import com.tvremote.core.CustomKey
import com.tvremote.core.TvKind

/** Change what one coloured key sends, try it on the TV, and keep what works. */
@Composable
fun KeyEditor(controller: Controller, index: Int, onClose: () -> Unit) {
    val tv = controller.selectedTv
    val kind = tv?.kind ?: TvKind.AndroidTv
    val keys = controller.keysFor(tv).map { it.copy() }
    val key = keys.getOrNull(index) ?: run { onClose(); return }
    val presets = CustomKey.presets(kind)
    var label by remember { mutableStateOf(key.label) }
    var value by remember { mutableStateOf(key.value) }

    AlertDialog(
        onDismissRequest = onClose,
        containerColor = N4.Sheet,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(22.dp, 8.dp).clip(RoundedCornerShape(4.dp)).background(N4.slot(key.slot)))
                Spacer(Modifier.width(10.dp))
                Text("${key.slot} key", color = N4.Text)
            }
        },
        text = {
            Column {
                OutlinedTextField(
                    value = label, onValueChange = { label = it.take(14) }, singleLine = true,
                    label = { Text("Name on the button") }, modifier = Modifier.fillMaxWidth(),
                )
                Text("Sends", Modifier.padding(top = 14.dp, bottom = 4.dp), color = N4.TextDim, fontSize = 13.sp)
                Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                    for ((v, name) in presets) {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                .clickable(role = Role.RadioButton) { value = v }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = value == v, onClick = { value = v })
                            Text(name, Modifier.weight(1f), color = N4.Text, fontSize = 14.sp)
                            Text(v, color = N4.TextDim, fontSize = 12.sp)
                        }
                    }
                }
                OutlinedTextField(
                    value = value, onValueChange = { value = it.trim().take(24) }, singleLine = true,
                    label = { Text(if (kind == TvKind.Lg) "Or any LG button name" else "Or any Android key code") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { controller.testCustom(value) }, enabled = controller.isConnected && value.isNotBlank()) {
                        Text("Test on the TV")
                    }
                    TextButton(onClick = {
                        val d = CustomKey.defaults(kind)[index]
                        label = d.label; value = d.value
                    }) { Text("Default") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                keys[index].label = label.trim().ifEmpty { key.slot }
                keys[index].value = value.trim()
                controller.updateCustomKeys(keys)
                onClose()
            }, enabled = value.isNotBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}
