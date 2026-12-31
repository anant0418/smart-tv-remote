package com.tvremote.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvremote.app.AppState
import com.tvremote.core.AndroidTvPairing
import com.tvremote.core.Controller
import com.tvremote.core.DiscoveredTv
import com.tvremote.core.LgSession
import com.tvremote.core.PairingPhase
import com.tvremote.core.SessionPhase
import com.tvremote.core.SessionState
import com.tvremote.core.TvKind
import com.tvremote.core.TvSessionListener

private enum class Step { Idle, Connecting, EnterCode, WaitAccept, EnterPin, Verifying, Failed }

/** Find a TV on this Wi‑Fi and pair once: a code for Android TV, Accept (or a PIN) for LG. */
@Composable
fun AddTvScreen(controller: Controller, tick: Int, preselect: String?, canGoBack: Boolean, onDone: () -> Unit) {
    val manual = remember { mutableStateListOf<DiscoveredTv>() }
    var selected by remember { mutableStateOf<DiscoveredTv?>(null) }
    var step by remember { mutableStateOf(Step.Idle) }
    var error by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var usePin by remember { mutableStateOf(false) }
    var showIp by remember { mutableStateOf(false) }
    var ip by remember { mutableStateOf("") }
    var ipKind by remember { mutableStateOf(TvKind.AndroidTv) }
    var android by remember { mutableStateOf<AndroidTvPairing?>(null) }
    var lg by remember { mutableStateOf<LgSession?>(null) }

    fun cancelSessions() {
        android?.cancel(); android = null
        lg?.stop(); lg = null
    }
    DisposableEffect(Unit) { onDispose { cancelSessions() } }
    BackHandler(enabled = canGoBack) { onDone() }

    val candidates = buildList {
        addAll(controller.discovered)
        if (preselect != null && none { it.name == preselect }) {
            controller.settings.tvs.firstOrNull { it.name == preselect }?.let { add(0, DiscoveredTv(it.name, it.host, it.kind)) }
        }
        manual.filter { m -> none { it.host == m.host } }.forEach { add(it) }
    }

    fun start(tv: DiscoveredTv) {
        cancelSessions()
        error = null; code = ""; progress = ""
        step = Step.Connecting
        if (tv.kind == TvKind.AndroidTv) {
            val id = controller.identity
            if (id == null) { step = Step.Failed; error = controller.identityError ?: "This phone's remote key isn't available."; return }
            var pairing: AndroidTvPairing? = null
            pairing = AndroidTvPairing(tv.host, id, AppState.scheduler, "Android phone") { phase, text ->
                if (pairing === android) when (phase) {
                    PairingPhase.Connecting -> step = Step.Connecting
                    PairingPhase.WaitingForCode -> step = Step.EnterCode
                    PairingPhase.Verifying -> step = Step.Verifying
                    PairingPhase.Failed -> { step = Step.Failed; error = text ?: "Pairing didn't finish." }
                    PairingPhase.Paired -> {
                        android = null
                        controller.didPair(tv.name, tv.host, TvKind.AndroidTv, null)
                        onDone()
                    }
                }
            }
            android = pairing
            pairing.start()
        } else {
            var key: String? = null
            val session = LgSession(tv.host, null, AppState.scheduler, usePin)
            session.onStep = { progress = it }
            session.onRegistered = { key = it }
            session.listener = object : TvSessionListener {
                override fun onState(state: SessionState) {
                    if (session !== lg) return
                    when (state.phase) {
                        SessionPhase.Connecting -> step = Step.Connecting
                        SessionPhase.WaitingForApproval -> step = if (usePin) Step.EnterPin else Step.WaitAccept
                        SessionPhase.Connected -> {
                            session.stop()
                            lg = null
                            val k = key
                            if (k == null) { step = Step.Failed; error = "The TV didn't give this phone a key." }
                            else { controller.didPair(tv.name, tv.host, TvKind.Lg, k); onDone() }
                        }
                        SessionPhase.Disconnected, SessionPhase.NeedsPairing -> {
                            session.stop(); lg = null
                            step = Step.Failed; error = state.reason ?: "Pairing didn't finish."
                        }
                    }
                }
            }
            lg = session
            session.start()
        }
    }

    fun choose(tv: DiscoveredTv) {
        if (selected == tv && step != Step.Idle && step != Step.Failed) return
        selected = tv
        usePin = false
        start(tv)
    }

    // Pick the TV by itself when there's an obvious one.
    LaunchedEffect(tick) {
        if (selected != null) return@LaunchedEffect
        val pick = if (preselect != null) candidates.firstOrNull { it.name == preselect }
                   else candidates.filter { !controller.isSaved(it.name) }.singleOrNull()
        pick?.let { choose(it) }
    }

    Column(Modifier.fillMaxSize().background(N4.Background).systemBarsPadding().imePadding()) {
        Row(Modifier.padding(start = 4.dp, top = 8.dp, end = 12.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            if (canGoBack) IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = N4.Text) }
            else Spacer(Modifier.width(16.dp))
            Text("Add a TV", Modifier.weight(1f), color = N4.Text, fontSize = 22.sp)
        }

        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Found on this Wi‑Fi", Modifier.weight(1f), color = N4.TextDim, fontSize = 14.sp)
                if (controller.isScanning) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = N4.Primary)
                TextButton(onClick = { controller.searchNow() }) { Text("Search again", color = N4.Primary) }
            }
            if (candidates.isEmpty()) {
                Text(
                    "Looking for Android TV, Google TV and LG TVs… Make sure the TV is on and on the same Wi‑Fi. " +
                        "On LG, turn on LG Connect Apps in the TV's network settings.",
                    Modifier.padding(vertical = 12.dp), color = N4.TextDim, fontSize = 13.sp, lineHeight = 19.sp,
                )
            }
            for (tv in candidates) {
                val isSelected = selected?.host == tv.host && selected?.kind == tv.kind
                Row(
                    Modifier.padding(bottom = 10.dp).fillMaxWidth().heightIn(min = 72.dp)
                        .clip(RoundedCornerShape(16.dp)).background(N4.Raised)
                        .border(2.dp, if (isSelected) N4.Primary else N4.Raised, RoundedCornerShape(16.dp))
                        .clickable(role = Role.Button) { choose(tv) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(N4.OnPrimary), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Tv, null, tint = N4.Primary, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tv.name, color = N4.Text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text("${tv.kind.displayName} · ${tv.host}" + if (controller.isSaved(tv.name)) " · paired" else "",
                            color = N4.TextDim, fontSize = 13.sp)
                    }
                }
            }
            if (!showIp) {
                TextButton(onClick = { showIp = true }) { Text("Not listed? Enter its IP address", color = N4.Primary) }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    FilterChip(selected = ipKind == TvKind.AndroidTv, onClick = { ipKind = TvKind.AndroidTv }, label = { Text("Android / Google TV") })
                    FilterChip(selected = ipKind == TvKind.Lg, onClick = { ipKind = TvKind.Lg }, label = { Text("LG webOS") })
                }
                val valid = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(ip.trim())
                    ?.groupValues?.drop(1)?.all { it.toInt() in 0..255 } == true
                fun useIp() {
                    if (!valid) return
                    val host = ip.trim()
                    val tv = DiscoveredTv(DiscoveredTv.genericName(ipKind, host), host, ipKind)
                    manual.removeAll { it.host == host }
                    manual.add(tv)
                    choose(tv)
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    OutlinedTextField(
                        value = ip, onValueChange = { ip = it.filter { c -> c.isDigit() || c == '.' }.take(15) },
                        label = { Text("TV's IP address, e.g. 192.168.1.6") }, singleLine = true, modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { useIp() }),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { useIp() }, enabled = valid) { Text("Use") }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // Pairing panel
        selected?.let { tv ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(N4.Sheet)
                    .padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val isLg = tv.kind == TvKind.Lg
                Text(
                    when {
                        step == Step.Failed -> "Pairing with ${tv.name} didn't finish"
                        isLg && usePin -> "Enter the PIN on the LG TV"
                        isLg -> "Accept on the LG TV"
                        else -> "Enter the code on ${tv.name}"
                    },
                    color = N4.Text, fontSize = 22.sp, lineHeight = 28.sp,
                )
                Text(
                    when (step) {
                        Step.Idle, Step.Connecting -> if (isLg && progress.isNotEmpty()) progress else "Connecting to ${tv.name}…"
                        Step.EnterCode -> "A 6‑character code is showing on the TV now."
                        Step.WaitAccept -> "A prompt is showing on the TV. Choose Accept with the TV's own remote."
                        Step.EnterPin -> "Type the PIN the TV is showing."
                        Step.Verifying -> "Checking…"
                        Step.Failed -> error ?: ""
                    },
                    color = if (step == Step.Failed) N4.Power else N4.TextDim, fontSize = 14.sp, lineHeight = 20.sp,
                )
                if (step == Step.EnterCode || step == Step.EnterPin || (step == Step.Verifying && !isLg)) {
                    val pin = step == Step.EnterPin
                    val ready = if (pin) code.length >= 4 else code.length == 6
                    fun submit() {
                        if (!ready) return
                        if (pin) { step = Step.Verifying; lg?.submitPin(code) }
                        else if (android?.submit(code) != true) { error = "That code doesn't match the one on the TV."; code = "" }
                        else error = null
                    }
                    OutlinedTextField(
                        value = code,
                        onValueChange = { v ->
                            code = if (pin) v.filter { it.isDigit() }.take(8)
                                   else v.uppercase().filter { it in "0123456789ABCDEF" }.take(6)
                            error = null
                        },
                        label = { Text(if (pin) "PIN" else "Code on the TV") },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 24.sp, letterSpacing = 6.sp, color = N4.Text),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (pin) KeyboardType.NumberPassword else KeyboardType.Ascii,
                            capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = step != Step.Verifying,
                    )
                    error?.takeIf { step != Step.Failed }?.let { Text(it, color = N4.Power, fontSize = 13.sp) }
                    Button(
                        onClick = { submit() }, enabled = ready && step != Step.Verifying, modifier = Modifier.fillMaxWidth().height(48.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = N4.Primary, contentColor = N4.OnPrimary),
                    ) { Text("Pair", fontWeight = FontWeight.Medium) }
                }
                if (isLg && !usePin && step != Step.Failed) {
                    OutlinedButton(onClick = { usePin = true; start(tv) }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                        Text("TV shows a PIN instead", color = N4.Primary)
                    }
                }
                if (step == Step.Failed) {
                    Button(onClick = { start(tv) }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Try again") }
                }
                Text("You pair once. The phone keeps the TV's key.", color = N4.TextDim, fontSize = 12.sp)
            }
        }
    }
}
