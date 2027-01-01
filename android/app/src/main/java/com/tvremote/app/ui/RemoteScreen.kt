package com.tvremote.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvremote.core.ConnectionKind
import com.tvremote.core.Controller
import com.tvremote.core.CustomKey
import com.tvremote.core.RemoteCommand
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The whole app: the remote, or the Add a TV screen. */
@Composable
fun RemoteApp(controller: Controller) {
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(controller) {
        val listener: () -> Unit = { tick++ }
        controller.addListener(listener)
        onDispose { controller.removeListener(listener) }
    }
    var status by remember { mutableStateOf("") }
    DisposableEffect(controller) {
        controller.onToast = { status = it }
        onDispose { controller.onToast = null }
    }
    var adding by rememberSaveable { mutableStateOf(false) }
    var preselect by rememberSaveable { mutableStateOf<String?>(null) }

    if (adding || controller.settings.tvs.isEmpty()) {
        AddTvScreen(
            controller = controller,
            tick = tick,
            preselect = preselect,
            canGoBack = controller.settings.tvs.isNotEmpty(),
            onDone = { adding = false; preselect = null },
        )
    } else {
        val onAddTv: (String?) -> Unit = { name -> preselect = name; adding = true; controller.searchNow() }
        if (controller.settings.layout == "classic") {
            RemoteScreen(controller = controller, tick = tick, status = status, onStatus = { status = it }, onAddTv = onAddTv)
        } else {
            CircleScreen(controller = controller, tick = tick, status = status, onStatus = { status = it }, onAddTv = onAddTv)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RemoteScreen(controller: Controller, tick: Int, status: String, onStatus: (String) -> Unit, onAddTv: (String?) -> Unit) {
    val tv = controller.selectedTv
    val keys = controller.keysFor(tv)
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Int?>(null) }

    // The type sheet opens by itself when the TV shows its keyboard.
    LaunchedEffect(controller.isTvKeyboardOpen) {
        if (controller.isTvKeyboardOpen) sheet = "type"
    }
    // Clear the last action after a moment.
    LaunchedEffect(status) {
        if (status.isNotEmpty()) { delay(2500); onStatus("") }
    }
    fun send(command: RemoteCommand, label: String) {
        controller.send(command)
        onStatus(label)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(N4.Background)
            .systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        // Which TV, and power
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvSwitch(controller, tick, Modifier.weight(1f), onAddTv)
            RoundIconButton(
                Icons.Filled.PowerSettingsNew, "Power", size = 52, background = N4.Raised, tint = N4.Power,
            ) { send(RemoteCommand.Power, "Power") }
        }

        Banner(controller, tick, onAddTv)

        // Language and subtitles first: the keys used most, one tap each
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            keys.take(2).forEachIndexed { index, key ->
                OutlinedChip(
                    modifier = Modifier.weight(1f),
                    onClick = { controller.sendCustom(key); onStatus(key.label) },
                    onLongClick = { editing = index },
                    description = "${key.label}. Hold to change what it sends",
                ) {
                    Box(Modifier.size(16.dp, 6.dp).clip(RoundedCornerShape(3.dp)).background(N4.slot(key.slot)))
                    Spacer(Modifier.width(8.dp))
                    Text(key.label, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            OutlinedChip(Modifier.width(56.dp), onClick = { sheet = "num" }, description = "Channel number") {
                Text("123", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
            OutlinedChip(
                Modifier.width(56.dp), onClick = { sheet = "type" }, description = "Type on the TV",
                borderColor = if (controller.isTvKeyboardOpen) N4.Primary else N4.Outline,
            ) {
                Text("Aa", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }

        // D-pad
        Column(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            DPad(
                modifier = Modifier.fillMaxWidth(0.86f).weight(1f, fill = false),
                onKey = { command, label -> send(command, label) },
            )
            Text(
                statusLine(controller, status),
                Modifier.padding(top = 10.dp).height(20.dp),
                color = N4.TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            PillButton(Modifier.weight(1f).height(72.dp), "Back", onClick = { send(RemoteCommand.Back, "Back") }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(26.dp))
            }
            PillButton(Modifier.weight(1.4f).height(80.dp), "Home", onClick = { send(RemoteCommand.Home, "Home") }) {
                Icon(Icons.Filled.Home, null, Modifier.size(30.dp))
            }
            PillButton(Modifier.weight(1f).height(72.dp), "Play or pause", onClick = { send(RemoteCommand.PlayPause, "Play/pause") }) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(24.dp))
                Icon(Icons.Filled.Pause, null, Modifier.size(20.dp))
            }
        }

        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PillButton(Modifier.weight(0.8f).height(56.dp), "Mute", onClick = { send(RemoteCommand.Mute, "Mute") }) {
                Icon(Icons.AutoMirrored.Filled.VolumeOff, null, Modifier.size(22.dp))
            }
            PillButton(Modifier.weight(1f).height(56.dp), "Volume down", repeat = true, onClick = { send(RemoteCommand.VolumeDown, "Volume −") }) {
                Icon(Icons.AutoMirrored.Filled.VolumeDown, null, Modifier.size(24.dp))
            }
            PillButton(Modifier.weight(1f).height(56.dp), "Volume up", repeat = true, onClick = { send(RemoteCommand.VolumeUp, "Volume +") }) {
                Icon(Icons.AutoMirrored.Filled.VolumeUp, null, Modifier.size(24.dp))
            }
        }

        TextButton(
            onClick = { sheet = "more" },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(48.dp),
        ) {
            Icon(Icons.Filled.KeyboardArrowUp, null, tint = N4.Primary)
            Spacer(Modifier.width(6.dp))
            Text("More: apps, channels, all keys", color = N4.Primary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }

    when (sheet) {
        "more" -> MoreSheet(controller, tick, onClose = { sheet = null }, onStatus = onStatus, onEditKey = { editing = it }, onAddTv = onAddTv)
        "num" -> NumberSheet(onClose = { sheet = null }, onGo = { digits -> controller.sendChannel(digits); onStatus("Channel $digits") })
        "type" -> TypeSheet(controller, tick, onClose = { sheet = null }, onStatus = onStatus)
    }
    editing?.let { index ->
        KeyEditor(controller, index, onClose = { editing = null })
    }
}

private fun statusLine(controller: Controller, status: String): String {
    if (status.isNotEmpty()) return status
    val volume = controller.volume?.let { if (it.muted) " · muted" else " · volume ${it.level}" }.orEmpty()
    return when (controller.connection) {
        ConnectionKind.Connected -> if (controller.screenOn == false) "TV is in standby · Power turns it on" else (controller.currentApp ?: "Connected") + volume
        ConnectionKind.Connecting -> "Connecting…"
        ConnectionKind.WaitingForApproval -> "Accept on the TV"
        ConnectionKind.NeedsPairing -> "Needs pairing"
        ConnectionKind.Disconnected -> "Offline"
        ConnectionKind.Idle -> ""
    }
}

/** Saved TVs side by side: one tap switches. Hold one to pair it again or forget it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvSwitch(controller: Controller, tick: Int, modifier: Modifier, onAddTv: (String?) -> Unit) {
    val tvs = controller.settings.tvs
    val many = tvs.size > 2
    var menuFor by remember { mutableStateOf<String?>(null) }
    Box(
        modifier.height(52.dp).clip(RoundedCornerShape(26.dp)).background(N4.Well).padding(4.dp),
    ) {
        Row(
            Modifier.fillMaxSize().let { if (many) it.horizontalScroll(rememberScrollState()) else it },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (tv in tvs) {
                val selected = tv.name == controller.settings.selected
                val online = (selected && controller.isConnected) || controller.discovered.any { it.host == tv.host }
                Box(if (many) Modifier.width(132.dp).fillMaxHeight() else Modifier.weight(1f).fillMaxHeight()) {
                    Row(
                        Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(22.dp))
                            .background(if (selected) N4.Primary else Color.Transparent)
                            .combinedClickable(
                                onClick = { controller.select(tv.name) },
                                onLongClick = { menuFor = tv.name },
                                role = Role.Tab,
                                onClickLabel = "Use ${tv.name}",
                                onLongClickLabel = "Pair again or forget",
                            )
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(
                            if (!online) N4.Outline else if (selected) N4.OnlineOnPrimary else N4.Online))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            tv.name, color = if (selected) N4.OnPrimary else N4.TextDim, fontSize = 15.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DropdownMenu(expanded = menuFor == tv.name, onDismissRequest = { menuFor = null }) {
                        DropdownMenuItem(text = { Text("Pair again") }, onClick = { menuFor = null; onAddTv(tv.name) })
                        DropdownMenuItem(text = { Text("Forget ${tv.name}") }, onClick = { menuFor = null; controller.forget(tv.name) })
                    }
                }
            }
            if (tvs.size < 2) {
                Row(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(22.dp))
                        .combinedClickable(onClick = { onAddTv(null) }, role = Role.Button)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Filled.Add, null, tint = N4.TextDim, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add a TV", color = N4.TextDim, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

/** A line above the keys when something needs the person: pairing, Accept, a problem. */
@Composable
fun Banner(controller: Controller, tick: Int, onAddTv: (String?) -> Unit) {
    val tv = controller.selectedTv
    var action: Pair<String, () -> Unit>? = null
    val text: String? = when {
        controller.identityError != null -> controller.identityError
        controller.notice != null -> { action = "OK" to { controller.dismissNotice() }; controller.notice }
        controller.connection == ConnectionKind.WaitingForApproval -> "${tv?.name} is asking to allow this phone. Choose Accept with the TV's own remote."
        controller.connection == ConnectionKind.NeedsPairing -> {
            action = "Pair again" to { onAddTv(tv?.name) }
            controller.connectionReason ?: "This TV needs pairing again."
        }
        controller.connection == ConnectionKind.Disconnected && controller.connectionReason != "Paused" ->
            "${controller.connectionReason ?: "Offline"} · trying again…"
        else -> null
    }
    if (text == null) return
    Row(
        Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(N4.Raised)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f).padding(vertical = 6.dp), fontSize = 13.sp, color = N4.Text)
        action?.let { (label, run) -> TextButton(onClick = run) { Text(label, color = N4.Primary) } }
    }
}

@Composable
private fun DPad(modifier: Modifier, onKey: (RemoteCommand, String) -> Unit) {
    BoxWithConstraints(modifier.aspectRatio(1f)) {
        val d = maxWidth
        Box(Modifier.fillMaxSize().clip(CircleShape).background(N4.Well).border(1.dp, N4.Raised, CircleShape)) {
            val arrowW = d * 0.29f
            val arrowH = d * 0.27f
            DPadKey(Modifier.align(Alignment.TopCenter).padding(top = d * 0.03f).size(arrowW, arrowH), Icons.Filled.KeyboardArrowUp, "Up") { onKey(RemoteCommand.Up, "Up") }
            DPadKey(Modifier.align(Alignment.BottomCenter).padding(bottom = d * 0.03f).size(arrowW, arrowH), Icons.Filled.KeyboardArrowDown, "Down") { onKey(RemoteCommand.Down, "Down") }
            DPadKey(Modifier.align(Alignment.CenterStart).padding(start = d * 0.03f).size(arrowH, arrowW), Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Left") { onKey(RemoteCommand.Left, "Left") }
            DPadKey(Modifier.align(Alignment.CenterEnd).padding(end = d * 0.03f).size(arrowH, arrowW), Icons.AutoMirrored.Filled.KeyboardArrowRight, "Right") { onKey(RemoteCommand.Right, "Right") }
            PressBox(
                Modifier.align(Alignment.Center).size(d * 0.39f), CircleShape, N4.OkButton, "OK", repeat = false,
                onClick = { onKey(RemoteCommand.Ok, "OK") },
            ) {
                Text("OK", color = N4.Text, fontSize = 17.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun DPadKey(modifier: Modifier, icon: ImageVector, label: String, onClick: () -> Unit) {
    PressBox(modifier, RoundedCornerShape(50), Color.Transparent, label, repeat = true, onClick = onClick) {
        Icon(icon, null, tint = N4.TextDim, modifier = Modifier.size(34.dp))
    }
}

@Composable
fun PillButton(
    modifier: Modifier,
    label: String,
    repeat: Boolean = false,
    background: Color = N4.Well,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    PressBox(modifier, RoundedCornerShape(50), background, label, repeat, onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides N4.Text,
            ) { content() }
        }
    }
}

@Composable
fun RoundIconButton(icon: ImageVector, label: String, size: Int, background: Color, tint: Color, onClick: () -> Unit) {
    PressBox(Modifier.size(size.dp), CircleShape, background, label, repeat = false, onClick = onClick) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/**
 * A button that taps with a light buzz, and with [repeat] keeps sending while held (like a real
 * remote's arrows and volume).
 */
@Composable
fun PressBox(
    modifier: Modifier,
    shape: Shape,
    background: Color,
    label: String,
    repeat: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var pressed by remember { mutableStateOf(false) }
    val currentClick by androidx.compose.runtime.rememberUpdatedState(onClick)
    Box(
        modifier
            .clip(shape)
            .background(if (pressed) N4.Raised else background)
            .semantics {
                contentDescription = label
                role = Role.Button
                this.onClick(label = label) { currentClick(); true }
            }
            .pointerInput(repeat) {
                detectTapGestures(onPress = {
                    pressed = true
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    currentClick()
                    var job: Job? = null
                    if (repeat) job = scope.launch {
                        delay(450)
                        while (true) { currentClick(); delay(130) }
                    }
                    tryAwaitRelease()
                    job?.cancel()
                    pressed = false
                })
            },
        contentAlignment = Alignment.Center,
    ) { content() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OutlinedChip(
    modifier: Modifier,
    onClick: () -> Unit,
    description: String,
    onLongClick: (() -> Unit)? = null,
    borderColor: Color = N4.Outline,
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    Row(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .combinedClickable(
                onClick = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() },
                onLongClick = onLongClick?.let { l -> { haptics.performHapticFeedback(HapticFeedbackType.LongPress); l() } },
                role = Role.Button,
                onClickLabel = description,
            )
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides N4.Text) {
            content()
        }
    }
}

/** Shared so sheets can label colour keys the same way. */
fun keyLabel(key: CustomKey) = key.label.ifBlank { key.slot }

