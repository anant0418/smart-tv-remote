package com.tvremote.app.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvremote.core.ConnectionKind
import com.tvremote.core.Controller
import com.tvremote.core.RemoteCommand
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

private enum class Dir(val command: RemoteCommand, val label: String) {
    Up(RemoteCommand.Up, "up"), Down(RemoteCommand.Down, "down"),
    Left(RemoteCommand.Left, "left"), Right(RemoteCommand.Right, "right"),
}

/** Design T4: one circle. Joystick in the middle, volume along the top of the ring, Back · Audio · Home below. */
@Composable
fun CircleScreen(controller: Controller, tick: Int, status: String, onStatus: (String) -> Unit, onAddTv: (String?) -> Unit) {
    val tv = controller.selectedTv
    val keys = controller.keysFor(tv)
    val view = LocalView.current
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var menu by remember { mutableStateOf(false) }

    LaunchedEffect(controller.isTvKeyboardOpen) { if (controller.isTvKeyboardOpen) sheet = "type" }
    LaunchedEffect(status) { if (status.isNotEmpty()) { delay(2200); onStatus("") } }

    fun buzz(kind: Int = HapticFeedbackConstants.KEYBOARD_TAP) { view.performHapticFeedback(kind) }
    fun send(command: RemoteCommand, label: String) { buzz(); controller.send(command); onStatus(label) }

    Column(
        Modifier.fillMaxSize().background(N4.Background).systemBarsPadding().padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        // Which TV (tap to switch) and what's on
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                Column(
                    Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClickLabel = "Switch TV") { menu = true }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tv?.name ?: "No TV", color = N4.TextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Filled.ArrowDropDown, null, tint = N4.TextDim, modifier = Modifier.size(18.dp))
                    }
                    Text(headline(controller), color = N4.Text, fontSize = 22.sp, fontWeight = FontWeight.Medium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    for (t in controller.settings.tvs) {
                        DropdownMenuItem(
                            text = { Text((if (t.name == controller.settings.selected) "✓  " else "     ") + t.name) },
                            onClick = { menu = false; controller.select(t.name) },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Add a TV…") }, onClick = { menu = false; onAddTv(null) })
                    tv?.let { DropdownMenuItem(text = { Text("Pair ${it.name} again") }, onClick = { menu = false; onAddTv(it.name) }) }
                    tv?.let { DropdownMenuItem(text = { Text("Forget ${it.name}") }, onClick = { menu = false; controller.forget(it.name) }) }
                }
            }
            RoundIconButton(Icons.Filled.PowerSettingsNew, "Power", size = 48, background = N4.Raised, tint = N4.Power) {
                send(RemoteCommand.Power, "Power")
            }
        }

        Banner(controller, tick, onAddTv)

        Spacer(Modifier.weight(1f))
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val ring = min(maxWidth.value, 380f).dp
            Ring(
                size = ring,
                volume = controller.volume?.level,
                audioColor = N4.slot(keys.firstOrNull()?.slot ?: "Red"),
                audioLabel = keys.firstOrNull()?.let { keyLabel(it) } ?: "Audio",
                onVolume = { level -> controller.setVolume(level); onStatus("Volume $level") },
                onVolumeStep = { up -> send(if (up) RemoteCommand.VolumeUp else RemoteCommand.VolumeDown, if (up) "Volume +" else "Volume −") },
                onBack = { send(RemoteCommand.Back, "Back") },
                onHome = { send(RemoteCommand.Home, "Home") },
                onAudio = { buzz(); keys.firstOrNull()?.let { controller.sendCustom(it); onStatus(keyLabel(it)) } },
                onAudioHold = { editing = 0 },
                onArrow = { dir, speed ->
                    buzz()
                    controller.send(dir.command)
                    onStatus("Moving ${dir.label}" + when { speed > 2 -> " · fast"; speed > 1 -> " · faster"; else -> "" })
                },
                onOk = {
                    buzz(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
                    controller.send(RemoteCommand.Ok); onStatus("OK")
                },
                onTick = { buzz(HapticFeedbackConstants.CLOCK_TICK) },
            )
        }
        Text(
            status.ifEmpty { idleLine(controller) },
            Modifier.fillMaxWidth().padding(top = 18.dp).height(20.dp),
            color = N4.TextDim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.weight(1f))

        // Everything else, out of the way
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for ((label, open) in listOf("123" to "num", "Aa" to "type", "More" to "more")) {
                OutlinedChip(Modifier.weight(1f), onClick = { sheet = open }, description = when (open) {
                    "num" -> "Channel number"; "type" -> "Type on the TV"; else -> "More keys, apps and channels"
                }) { Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium) }
            }
        }
    }

    when (sheet) {
        "more" -> MoreSheet(controller, tick, onClose = { sheet = null }, onStatus = onStatus, onEditKey = { editing = it }, onAddTv = onAddTv)
        "num" -> NumberSheet(onClose = { sheet = null }, onGo = { digits -> controller.sendChannel(digits); onStatus("Channel $digits") })
        "type" -> TypeSheet(controller, tick, onClose = { sheet = null }, onStatus = onStatus)
    }
    editing?.let { index -> KeyEditor(controller, index, onClose = { editing = null }) }
}

private fun headline(controller: Controller): String = when (controller.connection) {
    ConnectionKind.Connected -> if (controller.screenOn == false) "TV is in standby · Power turns it on" else controller.currentApp ?: "Connected"
    ConnectionKind.Connecting -> "Connecting…"
    ConnectionKind.WaitingForApproval -> "Accept on the TV"
    ConnectionKind.NeedsPairing -> "Needs pairing"
    ConnectionKind.Disconnected -> "Offline"
    ConnectionKind.Idle -> "Add a TV"
}

private fun idleLine(controller: Controller) =
    if (controller.isConnected) "Push to move · lift for OK" else ""

/**
 * The ring. Drawn at 340 units and scaled to [size]: the volume arc runs over the top half, Back,
 * Audio and Home sit on the lower half, and the joystick fills the middle.
 */
@Composable
private fun Ring(
    size: Dp,
    volume: Int?,
    audioColor: Color,
    audioLabel: String,
    onVolume: (Int) -> Unit,
    onVolumeStep: (Boolean) -> Unit,
    onBack: () -> Unit,
    onHome: () -> Unit,
    onAudio: () -> Unit,
    onAudioHold: () -> Unit,
    onArrow: (Dir, Int) -> Unit,
    onOk: () -> Unit,
    onTick: () -> Unit,
) {
    val k = size / 340f
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    // Volume shown while the finger slides along the arc, before the TV answers.
    var dragVolume by remember { mutableStateOf<Int?>(null) }
    var lastSent by remember { mutableLongStateOf(0L) }
    val shown = dragVolume ?: volume ?: 0
    val currentOnVolume by rememberUpdatedState(onVolume)
    val currentOnTick by rememberUpdatedState(onTick)

    Box(Modifier.size(size)) {
        // Ring and volume arc
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                val c = Offset(this.size.width / 2f, this.size.height / 2f)
                val unit = this.size.width / 340f
                fun levelAt(p: Offset): Int? {
                    val dx = p.x - c.x
                    val up = c.y - p.y
                    val r = hypot(dx, up) / unit
                    if (r < 118 || r > 175 || up < -14 * unit) return null
                    val angle = Math.toDegrees(atan2(up.toDouble(), dx.toDouble())).coerceIn(0.0, 180.0)
                    return ((1 - angle / 180.0) * 100).roundToInt().coerceIn(0, 100)
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var level = levelAt(down.position) ?: return@awaitEachGesture
                    down.consume()
                    dragVolume = level
                    currentOnTick()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) break
                        change.consume()
                        val next = levelAt(change.position) ?: continue
                        if (next != level) {
                            if (abs(next - level) >= 2 || next == 0 || next == 100) currentOnTick()
                            level = next
                            dragVolume = next
                            val now = System.currentTimeMillis()
                            if (now - lastSent > 160) { lastSent = now; currentOnVolume(next) }
                        }
                    }
                    currentOnVolume(level)
                    val keep = level
                    scope.launch { delay(1500); if (dragVolume == keep) dragVolume = null }
                }
            },
        ) {
            val unit = this.size.width / 340f
            drawCircle(N4.Raised)
            val r = 146 * unit
            val topLeft = Offset(center.x - r, center.y - r)
            val arcSize = Size(2 * r, 2 * r)
            drawArc(Color(0xFF3A3B40), 180f, 180f, false, topLeft, arcSize, style = Stroke(24 * unit, cap = StrokeCap.Round))
            if (shown > 0) drawArc(N4.Primary, 180f, 180f * shown / 100f, false, topLeft, arcSize, style = Stroke(24 * unit, cap = StrokeCap.Round))
        }
        Text(
            "$shown", Modifier.offset(x = k * 150, y = k * 12).width(k * 40),
            color = if (shown in 42..58) N4.OnPrimary else N4.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        SmallRingButton(Modifier.offset(k * 4, k * 146), k * 48, "Volume down", onClick = { onVolumeStep(false) }) { Text("−", color = N4.Text, fontSize = 22.sp) }
        SmallRingButton(Modifier.offset(k * 288, k * 146), k * 48, "Volume up", onClick = { onVolumeStep(true) }) { Text("+", color = N4.Text, fontSize = 22.sp) }
        SmallRingButton(Modifier.offset(k * 46, k * 246), k * 48, "Back", onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = N4.Text, modifier = Modifier.size(22.dp))
        }
        SmallRingButton(Modifier.offset(k * 146, k * 288), k * 48, "$audioLabel. Hold to change it", onClick = onAudio, onLongClick = onAudioHold) {
            Box(Modifier.size(16.dp, 6.dp).clip(RoundedCornerShape(3.dp)).background(audioColor))
        }
        SmallRingButton(Modifier.offset(k * 246, k * 246), k * 48, "Home", onClick = onHome) {
            Icon(Icons.Filled.Home, null, tint = N4.Text, modifier = Modifier.size(22.dp))
        }

        Joystick(Modifier.offset(k * 56, k * 56), k * 228, k, density.density, onArrow, onOk)
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SmallRingButton(
    modifier: Modifier,
    size: Dp,
    label: String,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier.size(size).clip(CircleShape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, role = Role.Button, onClickLabel = label)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * The joystick: four arrow quarters and a thumb-sized OK knob. Press a quarter to move (hold to
 * repeat). Or push the knob: it moves while pushed, faster the further you push; lift without
 * pushing for OK.
 */
@Composable
private fun Joystick(modifier: Modifier, size: Dp, k: Dp, density: Float, onArrow: (Dir, Int) -> Unit, onOk: () -> Unit) {
    val scope = rememberCoroutineScope()
    var active by remember { mutableStateOf<Dir?>(null) }
    var knobX by remember { mutableFloatStateOf(0f) }
    var knobY by remember { mutableFloatStateOf(0f) }
    var speed by remember { mutableIntStateOf(1) }
    val currentArrow by rememberUpdatedState(onArrow)
    val currentOk by rememberUpdatedState(onOk)

    Box(
        modifier.size(size).clip(CircleShape).background(N4.Well)
            .semantics { contentDescription = "Joystick. Push to move, lift for OK" ; onClick(label = "OK") { currentOk(); true } }
            .pointerInput(Unit) {
                val unit = this.size.width / 228f
                val c = Offset(this.size.width / 2f, this.size.height / 2f)
                fun dirOf(v: Offset): Dir = if (abs(v.x) > abs(v.y)) (if (v.x > 0) Dir.Right else Dir.Left) else (if (v.y > 0) Dir.Down else Dir.Up)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val start = down.position - c
                    val onKnob = start.getDistance() <= 40 * unit
                    var repeat: Job? = null
                    var interval = 420L
                    fun startRepeat(dir: Dir) {
                        repeat?.cancel()
                        repeat = scope.launch {
                            delay(if (onKnob) interval else 400L)
                            while (true) {
                                speed = when { interval < 170 -> 3; interval < 300 -> 2; else -> 1 }
                                currentArrow(dir, speed)
                                delay(if (onKnob) interval else 130L)
                            }
                        }
                    }
                    if (!onKnob) {
                        // A quarter: press now, repeat while held.
                        val dir = dirOf(start)
                        active = dir
                        knobX = when (dir) { Dir.Left -> -14f; Dir.Right -> 14f; else -> 0f } * unit
                        knobY = when (dir) { Dir.Up -> -14f; Dir.Down -> 14f; else -> 0f } * unit
                        currentArrow(dir, 1)
                        startRepeat(dir)
                        do { val e = awaitPointerEvent(); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed })
                    } else {
                        // The knob: push to move.
                        var position = down.position
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: break
                            if (!change.pressed) break
                            change.consume()
                            position += change.positionChange()
                            val v = position - down.position
                            val distance = v.getDistance() / unit
                            val clamp = if (distance > 26) 26f / distance else 1f
                            knobX = v.x * clamp
                            knobY = v.y * clamp
                            if (distance < 14) {
                                if (active != null) { active = null; repeat?.cancel() }
                                continue
                            }
                            interval = (420 - (distance.coerceAtMost(70f) - 14f) / 56f * 310f).toLong().coerceIn(110L, 420L)
                            val dir = dirOf(v)
                            if (dir != active) {
                                active = dir
                                currentArrow(dir, 1)
                                startRepeat(dir)
                            }
                        }
                        if (active == null && (position - down.position).getDistance() / unit < 14) currentOk()
                    }
                    repeat?.cancel()
                    active = null
                    knobX = 0f; knobY = 0f
                    speed = 1
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val unit = this.size.width / 228f
            val line = Color(0xFF2C2D31)
            drawLine(line, Offset(33.4f * unit, 33.4f * unit), Offset(194.6f * unit, 194.6f * unit), 2 * unit)
            drawLine(line, Offset(194.6f * unit, 33.4f * unit), Offset(33.4f * unit, 194.6f * unit), 2 * unit)
            drawCircle(N4.Well, 44 * unit)
            drawCircle(line, 44 * unit, style = Stroke(2 * unit))
            active?.let { dir ->
                val p = when (dir) {
                    Dir.Up -> Offset(114f, 38f); Dir.Down -> Offset(114f, 190f)
                    Dir.Left -> Offset(38f, 114f); Dir.Right -> Offset(190f, 114f)
                }
                drawCircle(N4.Primary.copy(alpha = 0.18f), 38 * unit, Offset(p.x * unit, p.y * unit))
            }
        }
        ArrowIcon(Icons.Filled.KeyboardArrowUp, Alignment.TopCenter, k, active == Dir.Up)
        ArrowIcon(Icons.Filled.KeyboardArrowDown, Alignment.BottomCenter, k, active == Dir.Down)
        ArrowIcon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, Alignment.CenterStart, k, active == Dir.Left)
        ArrowIcon(Icons.AutoMirrored.Filled.KeyboardArrowRight, Alignment.CenterEnd, k, active == Dir.Right)
        Box(
            Modifier.align(Alignment.Center)
                .offset { IntOffset(knobX.roundToInt(), knobY.roundToInt()) }
                .size(k * 72).clip(CircleShape).background(N4.Primary),
            contentAlignment = Alignment.Center,
        ) { Text("OK", color = N4.OnPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.ArrowIcon(icon: ImageVector, alignment: Alignment, k: Dp, on: Boolean) {
    Box(Modifier.align(alignment).size(k * 76), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = if (on) N4.Primary else N4.TextDim, modifier = Modifier.size(30.dp))
    }
}
