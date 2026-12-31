package com.tvremote.app.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvremote.core.Controller
import com.tvremote.core.RemoteCommand

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = N4.Sheet,
    ) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp).navigationBarsPadding().imePadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Medium, color = N4.Text)
                TextButton(onClick = onClose) { Text("Done", color = N4.Primary, fontWeight = FontWeight.Medium) }
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun SheetKey(modifier: Modifier, label: String, filled: Boolean = false, dot: Color? = null, height: Int = 44, onClick: () -> Unit) {
    Row(
        modifier
            .height(height.dp)
            .clip(RoundedCornerShape(if (filled) 16.dp else 12.dp))
            .then(if (filled) Modifier.background(N4.SheetButton) else Modifier.border(1.dp, N4.Outline, RoundedCornerShape(12.dp)))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (dot != null) {
            Box(Modifier.size(12.dp, 6.dp).clip(RoundedCornerShape(3.dp)).background(dot))
            Spacer(Modifier.width(6.dp))
        }
        Text(label, color = N4.Text, fontSize = if (filled) 14.sp else 13.sp, fontWeight = if (filled) FontWeight.Medium else FontWeight.Normal, maxLines = 1)
    }
}

@Composable
private fun <T> Grid(items: List<T>, columns: Int, gap: Int = 8, cell: @Composable (Modifier, T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(gap.dp)) {
        for (row in items.chunked(columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap.dp)) {
                row.forEach { cell(Modifier.weight(1f), it) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 16.dp, bottom = 8.dp), color = N4.TextDim, fontSize = 13.sp, fontWeight = FontWeight.Medium)
}

/** Apps, channels and every other key, so the main screen can stay simple. */
@Composable
fun MoreSheet(
    controller: Controller,
    tick: Int,
    onClose: () -> Unit,
    onStatus: (String) -> Unit,
    onEditKey: (Int) -> Unit,
    onAddTv: (String?) -> Unit,
) {
    val keys = controller.keysFor(controller.selectedTv)
    Sheet("More", onClose) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Grid(controller.settings.apps, 3) { m, app ->
                SheetKey(m, app.name, filled = true, height = 56) { controller.launch(app); onStatus("Opening ${app.name}"); onClose() }
            }
            SectionTitle("Channels")
            Grid(controller.settings.channels, 3) { m, ch ->
                SheetKey(m, "${ch.name} ${ch.number}") { controller.sendChannel(ch.number); onStatus("Channel ${ch.number}"); onClose() }
            }
            SectionTitle("Keys")
            val extras = buildList<Triple<String, Color?, () -> Unit>> {
                keys.drop(2).forEach { k -> add(Triple(keyLabel(k), N4.slot(k.slot)) { controller.sendCustom(k); onStatus(keyLabel(k)) }) }
                add(Triple("Guide", null) { controller.send(RemoteCommand.Guide); onStatus("Guide") })
                add(Triple("Input", null) { controller.send(RemoteCommand.Input); onStatus("Input") })
                add(Triple("Settings", null) { controller.send(RemoteCommand.Settings); onStatus("TV settings") })
                add(Triple("Search", null) { controller.send(RemoteCommand.Search); onStatus("Search") })
                add(Triple("Ch +", null) { controller.send(RemoteCommand.ChannelUp); onStatus("Channel +") })
                add(Triple("Ch −", null) { controller.send(RemoteCommand.ChannelDown); onStatus("Channel −") })
                (1..3).forEach { h -> add(Triple("HDMI $h", null) { controller.switchInput(h); onStatus("HDMI $h") }) }
                add(Triple("Live TV", null) { controller.send(RemoteCommand.LiveTv); onStatus("Live TV") })
            }
            Grid(extras, 4) { m, (label, dot, run) -> SheetKey(m, label, dot = dot, onClick = run) }

            SectionTitle("Colour keys · hold Audio or Subtitles on the remote to change them")
            Grid(keys.indices.toList(), 4) { m, i ->
                SheetKey(m, "Edit ${keyLabel(keys[i])}", dot = N4.slot(keys[i].slot)) { onEditKey(i) }
            }

            SectionTitle("Layout")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val circle = controller.settings.layout != "classic"
                SheetKey(Modifier.weight(1f), (if (circle) "✓ " else "") + "Circle", filled = circle) { controller.setLayout("circle"); onClose() }
                SheetKey(Modifier.weight(1f), (if (!circle) "✓ " else "") + "Classic", filled = !circle) { controller.setLayout("classic"); onClose() }
            }

            SectionTitle("TVs")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetKey(Modifier.weight(1f), "Add a TV") { onClose(); onAddTv(null) }
                controller.selectedTv?.let { tv ->
                    SheetKey(Modifier.weight(1f), "Pair ${tv.name} again") { onClose(); onAddTv(tv.name) }
                }
            }
        }
    }
}

/** A number pad for channel numbers: the digits, then OK. */
@Composable
fun NumberSheet(onClose: () -> Unit, onGo: (String) -> Unit) {
    var digits by rememberSaveable { mutableStateOf("") }
    Sheet("Channel number", onClose) {
        Text(
            digits.ifEmpty { "–" }, Modifier.fillMaxWidth().padding(bottom = 10.dp),
            color = N4.Text, fontSize = 30.sp, fontWeight = FontWeight.Medium, letterSpacing = 4.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "del", "0", "go")
        Grid(keys, 3) { m, k ->
            val go = k == "go"
            Box(
                m.height(56.dp).clip(RoundedCornerShape(28.dp)).background(if (go) N4.Primary else N4.SheetButton)
                    .clickable(role = Role.Button, onClickLabel = when (k) { "del" -> "Delete"; "go" -> "Go to channel"; else -> k }) {
                        when (k) {
                            "del" -> digits = digits.dropLast(1)
                            "go" -> { if (digits.isNotEmpty()) onGo(digits); onClose() }
                            else -> if (digits.length < 4) digits += k
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                when (k) {
                    "del" -> Icon(Icons.AutoMirrored.Filled.Backspace, "Delete", tint = N4.Text)
                    "go" -> Text("Go", color = N4.OnPrimary, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                    else -> Text(k, color = N4.Text, fontSize = 22.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

/**
 * Type on the TV. While the TV shows its keyboard, every change goes to the TV as you type;
 * otherwise what you write (or say) is an instruction: "netflix", "volume 12", "channel 104".
 */
@Composable
fun TypeSheet(controller: Controller, tick: Int, onClose: () -> Unit, onStatus: (String) -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue("")) }
    var sent by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val live = controller.isTvKeyboardOpen
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun run(text: String) {
        if (text.isBlank()) return
        onStatus(controller.execute(text) ?: "Try: Netflix, volume 12, channel 104, off in 30 min")
        onClose()
    }

    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (result.resultCode != Activity.RESULT_OK || heard.isNullOrBlank()) return@rememberLauncherForActivityResult
        if (controller.isTvKeyboardOpen) {
            controller.typeInsert(heard)
            sent += heard
            field = TextFieldValue(sent, TextRange(sent.length))
        } else run(heard)
    }

    Sheet(if (live) "Typing on the TV" else "Type or say", onClose) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = field,
                onValueChange = { value ->
                    if (controller.isTvKeyboardOpen) {
                        val text = value.text
                        when {
                            text.startsWith(sent) -> controller.typeInsert(text.substring(sent.length))
                            sent.startsWith(text) -> controller.typeDelete(sent.length - text.length)
                            else -> { controller.typeDelete(sent.length); controller.typeInsert(text) }
                        }
                        sent = text
                    }
                    field = value
                },
                modifier = Modifier.weight(1f).focusRequester(focus),
                placeholder = { Text(if (live) "Type, it appears on the TV" else "Netflix, volume 12, channel 104…") },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = !live,
                    imeAction = if (live) ImeAction.Search else ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(
                    onSearch = { controller.typeEnter(); onClose() },
                    onGo = { run(field.text) },
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = N4.Primary, unfocusedBorderColor = N4.Outline,
                    focusedTextColor = N4.Text, unfocusedTextColor = N4.Text, cursorColor = N4.Primary,
                ),
            )
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(52.dp).clip(CircleShape).background(N4.Primary).clickable(role = Role.Button, onClickLabel = "Speak") {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                        .putExtra(RecognizerIntent.EXTRA_PROMPT, if (controller.isTvKeyboardOpen) "Say the text" else "Say what to do")
                    try { speech.launch(intent) } catch (_: ActivityNotFoundException) { onStatus("Speech isn't available on this phone") }
                },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Mic, "Speak", tint = N4.OnPrimary) }
        }
        Text(
            if (live) "The TV's keyboard is open, so letters go straight to it. Enter on your keyboard presses Enter on the TV."
            else "Opens by itself when the TV shows its keyboard. Or say what to do: “Netflix”, “volume 12”, “channel 104”, “off in 30 min”.",
            Modifier.padding(top = 10.dp), color = N4.TextDim, fontSize = 13.sp, lineHeight = 19.sp,
        )
    }
}
