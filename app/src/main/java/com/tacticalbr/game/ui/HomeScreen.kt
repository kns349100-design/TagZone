package com.tacticalbr.game.ui

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tacticalbr.game.data.levelOf
import com.tacticalbr.game.data.levelProgress
import com.tacticalbr.game.model.UdpDiscoveryPacket
import com.tacticalbr.game.network.NetStatus
import com.tacticalbr.game.viewmodel.GameViewModel

fun openWifiSettings(ctx: Context) {
    runCatching {
        ctx.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
fun HomeScreen(vm: GameViewModel) {
    val ctx = LocalContext.current
    val name by vm.name.collectAsStateWithLifecycle()
    val accuracy by vm.accuracyM.collectAsStateWithLifecycle()
    val hasFix by vm.hasFix.collectAsStateWithLifecycle()
    val net by vm.netStatus.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val online by vm.online.collectAsStateWithLifecycle()
    val relayUrl by vm.relayUrl.collectAsStateWithLifecycle()
    val mock by vm.mockLocation.collectAsStateWithLifecycle()
    val xp by vm.xp.collectAsStateWithLifecycle()
    val statMatches by vm.statMatches.collectAsStateWithLifecycle()
    val statWins by vm.statWins.collectAsStateWithLifecycle()
    val statKills by vm.statKills.collectAsStateWithLifecycle()
    var showJoin by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showHelp by remember { mutableStateOf(false) }

    val pulse by rememberInfiniteTransition(label = "logo").animateFloat(
        0.85f, 1.15f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Reverse), label = "pulse"
    )

    Box(Modifier.fillMaxSize().background(TZ.Bg)) {
        // ---- top-left profile
        Row(
            Modifier.align(Alignment.TopStart).padding(16.dp).clip(RoundedCornerShape(50))
                .background(TZ.Panel).clickable { showSettings = true }.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Avatar(name, TZ.Orange, 30.dp)
            Spacer(Modifier.width(8.dp))
            Text(name, color = TZ.Text, fontWeight = FontWeight.Bold)
            Text("  (settings)", color = TZ.Dim, fontSize = 10.sp)
        }

        // ---- top-right status chips
        Row(Modifier.align(Alignment.TopEnd).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val netOk = net != NetStatus.NONE
            if (online) {
                StatusChip("ONLINE mode (internet)", TZ.Cyan)
            } else {
                StatusChip(
                    when (net) { NetStatus.WIFI -> "Wi-Fi connected"; NetStatus.HOTSPOT -> "Hotspot ON"; NetStatus.NONE -> "No Wi-Fi / Hotspot" },
                    if (netOk) TZ.Green else TZ.Red,
                    Modifier.clickable { openWifiSettings(ctx) }
                )
            }
            val gpsColor = when { !hasFix -> TZ.Yellow; accuracy in 0.1f..12f -> TZ.Green; else -> TZ.Yellow }
            StatusChip(
                if (!hasFix) "GPS searching..." else "GPS +-${accuracy.toInt()}m",
                gpsColor
            )
            Text("How to Play", color = TZ.Dim, fontSize = 12.sp,
                modifier = Modifier.clickable { showHelp = true }.padding(horizontal = 6.dp, vertical = 8.dp))
        }

        // ---- profile card (name, level, XP bar, stats)
        ProfileCard(name, xp, statMatches, statWins, statKills, Modifier.align(Alignment.CenterEnd).padding(end = 36.dp, top = 20.dp))

        // ---- main column
        Column(
            Modifier.align(Alignment.CenterStart).padding(start = 40.dp).widthIn(max = 400.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Canvas(Modifier.size(38.dp)) {
                    val c = center; val r = size.minDimension * 0.30f * pulse
                    drawCircle(TZ.Orange, r, c, style = Stroke(3.dp.toPx()))
                    drawLine(TZ.Orange, Offset(c.x - r * 1.6f, c.y), Offset(c.x - r * 0.5f, c.y), 3.dp.toPx())
                    drawLine(TZ.Orange, Offset(c.x + r * 0.5f, c.y), Offset(c.x + r * 1.6f, c.y), 3.dp.toPx())
                    drawLine(TZ.Orange, Offset(c.x, c.y - r * 1.6f), Offset(c.x, c.y - r * 0.5f), 3.dp.toPx())
                    drawLine(TZ.Orange, Offset(c.x, c.y + r * 0.5f), Offset(c.x, c.y + r * 1.6f), 3.dp.toPx())
                }
                Spacer(Modifier.width(10.dp))
                Text("TAG ZONE", color = TZ.Text, fontSize = 38.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
            }
            Text("Phone ko remote ki tarah pakdo. Point karo, dabao.", color = TZ.Dim, fontSize = 13.sp)

            // how do we connect?
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ConnChip("WI-FI / HOTSPOT", !online, Modifier.weight(1f)) { vm.setOnline(false) }
                ConnChip("ONLINE (internet)", online, Modifier.weight(1f)) { vm.setOnline(true) }
            }
            if (online && relayUrl.isBlank()) {
                Text("Online ke liye Settings me 'Online server URL' daalo (relay/README).",
                    color = TZ.Yellow, fontSize = 11.sp, modifier = Modifier.clickable { showSettings = true })
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TzButton("1 vs 1", { vm.createRoom(1) }, Modifier.weight(1f), enabled = !busy, height = 56.dp)
                TzButton("2 vs 2", { vm.createRoom(2) }, Modifier.weight(1f), enabled = !busy, height = 56.dp)
            }
            TzButton("CUSTOM ROOM  (friends + enemies, code se)", { vm.createRoom(0) }, Modifier.fillMaxWidth(), filled = false,
                enabled = !busy, height = 46.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TzButton("JOIN WITH CODE", { showJoin = true }, Modifier.weight(1f), color = TZ.Green, filled = false,
                    enabled = !busy, height = 46.dp)
                TzButton("TRAINING", { vm.startTraining() }, Modifier.weight(1f), color = TZ.Blue, filled = false,
                    enabled = !busy, height = 46.dp)
            }
            if (mock) {
                Text("MOCK LOCATION ON - fake GPS band karo, warna tumhari position ignore hogi.",
                    color = TZ.Red, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            if (busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = TZ.Orange, modifier = Modifier.size(20.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Connect ho raha hai...", color = TZ.Dim, fontSize = 12.sp)
                }
            }
            if (!online && net == NetStatus.NONE) {
                Text("Pehle hotspot ON karo (host) ya dost ke hotspot / Wi-Fi se judo. Ya ONLINE chuno. Tap: Wi-Fi settings.",
                    color = TZ.Yellow, fontSize = 12.sp, modifier = Modifier.clickable { openWifiSettings(ctx) })
            }
            notice?.let {
                Text(it, color = TZ.Yellow, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { vm.consumeNotice() })
            }
        }
    }

    if (showJoin) JoinSheet(vm, onDismiss = { showJoin = false })
    if (showSettings) SettingsDialog(vm) { showSettings = false }
    if (showHelp) HelpDialog { showHelp = false }
}

@Composable
private fun ConnChip(text: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(50)).background(if (selected) TZ.Orange else TZ.Panel)
            .clickable(onClick = onClick).padding(vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = if (selected) Color.Black else TZ.Dim, fontSize = 11.sp, fontWeight = FontWeight.Black, maxLines = 1)
    }
}

@Composable
private fun StatusChip(text: String, color: Color, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(TZ.Panel).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(text, color = TZ.Text, fontSize = 12.sp)
    }
}

// ------------------------------------------------------------------ join sheet
@Composable
private fun JoinSheet(vm: GameViewModel, onDismiss: () -> Unit) {
    val rooms by vm.rooms.collectAsStateWithLifecycle()
    val onlineMode by vm.online.collectAsStateWithLifecycle()
    var code by remember { mutableStateOf("") }
    var ip by remember { mutableStateOf("") }
    var showIp by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        vm.startScan()
        onDispose { vm.stopScan() }
    }
    val dots by rememberInfiniteTransition(label = "scan").animateFloat(
        0.3f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "scanA"
    )

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth(0.9f).clip(RoundedCornerShape(20.dp)).background(TZ.Panel).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("JOIN ROOM", color = TZ.Text, fontWeight = FontWeight.Black, fontSize = 20.sp, modifier = Modifier.weight(1f))
                Text("CLOSE", color = TZ.Dim, fontSize = 12.sp, modifier = Modifier.clickable { onDismiss() }.padding(8.dp))
            }
            // 1) type the code -> auto joins on the 4th digit
            OutlinedTextField(
                value = code,
                onValueChange = { v ->
                    val d = v.filter { it.isDigit() }.take(4)
                    code = d
                    if (d.length == 4) { onDismiss(); vm.joinByCode(d) }
                },
                singleLine = true,
                label = { Text("4-digit room code") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            if (onlineMode) {
                Text("ONLINE mode: sirf dost ka 4-digit code daalo, wo internet se connect ho jayega.", color = TZ.Cyan, fontSize = 12.sp)
            } else {
            // 2) or tap a nearby room
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(TZ.Green.copy(alpha = dots)))
                Spacer(Modifier.width(8.dp))
                Text("NEARBY ROOMS (auto scan)", color = TZ.Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            if (rooms.isEmpty()) {
                Text("Abhi koi room nahi dikha. Dost ne CREATE ROOM kiya? Tum uske hotspot / same Wi-Fi par ho?",
                    color = TZ.Dim, fontSize = 12.sp)
            } else {
                LazyColumn(Modifier.heightIn(max = 150.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(rooms) { r -> RoomRow(r) { onDismiss(); vm.joinRoom(r) } }
                }
            }
            }
            if (!onlineMode && !showIp) {
                Text("Room nahi dikh raha? IP se join karo", color = TZ.Blue, fontSize = 12.sp,
                    modifier = Modifier.clickable { showIp = true })
            } else if (!onlineMode) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = ip, onValueChange = { ip = it.filter { c -> c.isDigit() || c == '.' }.take(15) },
                        singleLine = true, label = { Text("Host IP (e.g. 192.168.43.1)") }, modifier = Modifier.weight(1f)
                    )
                    val valid = Regex("""^(\d{1,3}\.){3}\d{1,3}$""").matches(ip.trim())
                    TzButton("GO", { onDismiss(); vm.joinByIp(ip) }, enabled = valid, height = 44.dp)
                }
            }
        }
    }
}

@Composable
private fun RoomRow(r: UdpDiscoveryPacket, onJoin: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(TZ.PanelHi).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Avatar(r.roomName, TZ.Orange, 38.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(r.roomName, color = TZ.Text, fontWeight = FontWeight.Bold, maxLines = 1)
            Text("CODE ${r.roomCode}  |  ${r.playerCount} player", color = TZ.Dim, fontSize = 11.sp)
        }
        TzButton("JOIN", onJoin, color = TZ.Green, height = 40.dp)
    }
}

// ------------------------------------------------------------------ dialogs
@Composable
private fun ProfileCard(name: String, xp: Int, matches: Int, wins: Int, kills: Int, modifier: Modifier) {
    Column(
        modifier.width(210.dp).clip(RoundedCornerShape(16.dp)).background(TZ.Panel.copy(alpha = 0.94f)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(name, TZ.Orange, 36.dp)
            Spacer(Modifier.width(10.dp))
            Column {
                Text(name, color = TZ.Text, fontWeight = FontWeight.Bold, maxLines = 1)
                Text("LEVEL ${levelOf(xp)}", color = TZ.Orange, fontSize = 11.sp, fontWeight = FontWeight.Black)
            }
        }
        Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.12f))) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(levelProgress(xp)).background(TZ.Orange))
        }
        Text("${xp % 100} / 100 XP", color = TZ.Dim, fontSize = 10.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ProfileStat("MATCHES", matches)
            ProfileStat("WINS", wins)
            ProfileStat("KILLS", kills)
        }
    }
}

@Composable
private fun ProfileStat(label: String, value: Int) {
    Column {
        Text("$value", color = TZ.Text, fontWeight = FontWeight.Black, fontSize = 16.sp)
        Text(label, color = TZ.Dim, fontSize = 8.sp)
    }
}

@Composable
private fun HelpDialog(onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.widthIn(max = 600.dp).fillMaxWidth(0.92f).heightIn(max = 320.dp)
                .clip(RoundedCornerShape(20.dp)).background(TZ.Panel).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("HOW TO PLAY", color = TZ.Text, fontWeight = FontWeight.Black, fontSize = 20.sp, modifier = Modifier.weight(1f))
                Text("CLOSE", color = TZ.Dim, fontSize = 12.sp, modifier = Modifier.clickable { onDismiss() }.padding(8.dp))
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val lines = listOf(
                    "CONNECT" to "Ek dost phone ka HOTSPOT ON kare aur CREATE ROOM dabaye. Baaki sab uske hotspot se judo aur QUICK JOIN ya JOIN ROOM -> code.",
                    "MODES" to "Elimination: dusri team ko knock karo. Deathmatch: team ke 20 kills, 5s me respawn. Battle Royale: shrinking safe zone + loot, last squad jeetta hai. Training: ek phone, 15m aage virtual dummy.",
                    "FIRE" to "Screen par kahin bhi touch = fire. Hold = auto. Touch karke drag = thoda aim adjust. Bullet ko pahunchne me time lagta hai - chalte target ke aage aim karo.",
                    "HIT CIRCLE" to "Har player ke paas ek circle hota hai (radius 2-12m). Teer ki seedh us circle ko chhue to HIT. Chalte hue circle bada, scope (ADS) me chhota. GPS kharab ho to circle bada.",
                    "SCOPE (ADS)" to "Barrel ko seedha rakho aur 0.4s sthir raho: SCOPED. Radius chhota, range +15%.",
                    "RELOAD" to "Phone ko neeche jhatko (flick down). Server ammo ginta hai.",
                    "ABILITY / PING" to "Volume + = ability (25s cooldown). Volume - = teammates ko backup ping (Training me dummy yahan rakho).",
                    "GUN MODE" to "Phone seedha pakdo (camera side aage) = dim HUD. Chehre ki taraf jhukao = full HUD + radar.",
                    "LOOT" to "Loot ke 4m andar 2 second khade raho: auto pickup (medkit, armor, ammo, weapon crate).",
                    "REVIVE" to "Down teammate ke 2-3m paas jao, screen hold karo 4 second.",
                    "SAFETY" to "Sirf khule safe area me khelo, ajnabiyon par phone point mat karo."
                )
                items(lines) { (h, t) ->
                    Column {
                        Text(h, color = TZ.Orange, fontWeight = FontWeight.Black, fontSize = 12.sp)
                        Text(t, color = TZ.Text, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
