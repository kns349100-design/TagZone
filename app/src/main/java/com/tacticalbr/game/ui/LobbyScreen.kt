package com.tacticalbr.game.ui
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import android.content.Intent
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tacticalbr.game.model.Difficulty
import com.tacticalbr.game.model.GameMode
import com.tacticalbr.game.model.ModeConfig
import com.tacticalbr.game.model.Team
import com.tacticalbr.game.model.WeaponType
import com.tacticalbr.game.viewmodel.GameViewModel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun LobbyScreen(vm: GameViewModel) {
    val gs by vm.gameState.collectAsStateWithLifecycle()
    val me by vm.me.collectAsStateWithLifecycle()
    val isHost by vm.isHost.collectAsStateWithLifecycle()
    val calibrated by vm.isCalibrated.collectAsStateWithLifecycle()
    val connected by vm.isConnected.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val hasFix by vm.hasFix.collectAsStateWithLifecycle()
    val accuracy by vm.accuracyM.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }

    val players = gs?.players.orEmpty().filter { !it.isDummy }
    val cfg = gs?.config ?: ModeConfig()
    val myTeam = me?.team ?: Team.RED
    val weapon = me?.weapon ?: WeaponType.AK47
    val ability = me?.ability
    val allReady = players.isNotEmpty() && players.all { it.ready }
    val bothTeams = players.any { it.team == Team.RED } && players.any { it.team == Team.BLUE }
    // "need both teams" validation (Training = 1 phone is fine, solo Battle Royale needs 2 players)
    val rosterOk = when (cfg.mode) {
        GameMode.TRAINING -> true
        GameMode.BATTLE_ROYALE -> if (cfg.brSolo) players.size >= 2 else bothTeams
        GameMode.ELIMINATION, GameMode.DEATHMATCH -> bothTeams && (cfg.teamSize == 0 ||
            (players.count { it.team == Team.RED } == cfg.teamSize && players.count { it.team == Team.BLUE } == cfg.teamSize))
    }
    val anyMock = players.any { it.isMock }
    val tab = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(0) }
    val onlineRoom by vm.onlineRoom.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize().background(TZ.Bg).padding(16.dp)) {
        // ---- top bar
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("< Back", color = TZ.Dim, modifier = Modifier.clickable { vm.leaveRoom() }.padding(8.dp))
            Spacer(Modifier.weight(1f))
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable {
                    clipboard.setText(AnnotatedString(gs?.roomCode ?: "")); copied = true
                }.padding(horizontal = 10.dp)
            ) {
                Text(if (copied) "CODE COPIED" else if (onlineRoom) "ONLINE ROOM CODE (tap = copy)" else "ROOM CODE (tap = copy)", color = TZ.Dim, fontSize = 10.sp)
                Text(gs?.roomCode ?: "----", color = TZ.Orange, fontSize = 34.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp)
            }
            Spacer(Modifier.width(10.dp))
            TzButton("INVITE", {
                val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, vm.inviteText()) }
                runCatching { ctx.startActivity(Intent.createChooser(send, "Dost ko bulao").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }, color = TZ.Blue, filled = false, height = 38.dp)
            Spacer(Modifier.weight(1f))
            TeamToggle(myTeam) { vm.selectTeam(it) }
        }
        if (!connected) Text("Reconnecting...", color = TZ.Yellow, fontSize = 12.sp)
        if (!hasFix || accuracy > 15f) {
            Text(
                if (!hasFix) "GPS fix nahi mila - khule aasman me jao" else "GPS weak (+-${accuracy.toInt()}m) - khule me khelo, hit kam lagega",
                color = TZ.Yellow, fontSize = 12.sp
            )
        }
        notice?.let { Text(it, color = TZ.Yellow, fontSize = 12.sp, modifier = Modifier.clickable { vm.consumeNotice() }) }

        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // ---- squad
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("PLAYERS", "MAP", "RULES").forEachIndexed { i, label ->
                        Chip(label, tab.value == i, true, Modifier.weight(1f)) { tab.value = i }
                    }
                }
                if (tab.value == 0) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(players) { p ->
                        Column(
                            Modifier.width(92.dp).clip(RoundedCornerShape(16.dp))
                                .background(TZ.team(p.team).copy(alpha = 0.14f)).padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Avatar(p.name, TZ.team(p.team), 58.dp)
                            Spacer(Modifier.height(6.dp))
                            Text(p.name, color = TZ.Text, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text(
                                if (!p.connected) "offline" else if (p.ready) "READY" else "waiting",
                                color = if (p.ready && p.connected) TZ.Green else TZ.Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold
                            )
                            Text(if (p.isHost) "HOST" else p.weapon.displayName, color = if (p.isHost) TZ.Orange else TZ.Dim, fontSize = 10.sp)
                            // GPS accuracy indicator per player
                            val gCol = when {
                                p.isMock -> TZ.Red
                                !p.hasFix -> TZ.Yellow
                                p.accuracyM <= 8f -> TZ.Green
                                p.accuracyM <= 20f -> TZ.Yellow
                                else -> TZ.Red
                            }
                            Text(
                                when { p.isMock -> "MOCK GPS!"; !p.hasFix -> "no GPS"; else -> "GPS +-${p.accuracyM.toInt()}m" },
                                color = gCol, fontSize = 10.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    items(maxOf(0, 4 - players.size)) {
                        Column(
                            Modifier.width(92.dp).clip(RoundedCornerShape(16.dp)).background(TZ.Panel).padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Avatar("?", TZ.Dim, 58.dp)
                            Spacer(Modifier.height(6.dp))
                            Text("Waiting...", color = TZ.Dim, fontSize = 11.sp)
                            Text("Invite karo", color = TZ.Dim, fontSize = 10.sp)
                        }
                    }
                }
                    if (!calibrated) CalibrationCard(onSkip = vm::skipCalibration)
                }
                if (tab.value == 1) {
                    LiveMap(
                        players, me?.id, cfg.zoneCentreLat, cfg.zoneCentreLng,
                        if (cfg.mode == GameMode.BATTLE_ROYALE || cfg.lootEnabled) cfg.zoneRadiusM else 0,
                        Modifier.fillMaxWidth().height(230.dp).clip(RoundedCornerShape(16.dp))
                    )
                    Text("Real map: sabki live position (GPS circle = accuracy). Tiles ke liye internet chahiye.", color = TZ.Dim, fontSize = 11.sp)
                }
                if (tab.value == 2) ModePanel(vm, cfg, isHost)
                Text(
                    when {
                        anyMock -> "Kisi player ka MOCK GPS ON hai - band karwao"
                        !rosterOk -> when (cfg.mode) {
                            GameMode.BATTLE_ROYALE -> if (cfg.brSolo) "Solo BR: kam se kam 2 players chahiye" else "Dono teams me kam se kam 1 player chahiye (Team toggle)"
                            else -> if (cfg.teamSize > 0) "${cfg.teamSize} vs ${cfg.teamSize}: har team me ${cfg.teamSize} player chahiye (${players.size}/${cfg.teamSize * 2} aaye)"
                            else "Dono teams me kam se kam 1 player chahiye (Team toggle)"
                        }
                        !allReady -> "Sab ready -> host START dabata hai"
                        else -> "Sab ready! Host START dabaye"
                    },
                    color = TZ.Dim, fontSize = 12.sp
                )
            }

            // ---- loadout + ready
            Column(Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Panel(Modifier.fillMaxWidth()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("LOADOUT", color = TZ.Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Arrow("<") { vm.cycleWeapon(-1) }
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                GunIcon(Modifier.width(120.dp).height(40.dp), Color.White, long = weapon == WeaponType.AWM)
                                Text(weapon.displayName, color = TZ.Text, fontWeight = FontWeight.Black, fontSize = 16.sp)
                            }
                            Arrow(">") { vm.cycleWeapon(1) }
                        }
                        StatBar("DMG", weapon.damageBar, TZ.Orange)
                        StatBar("RNG", weapon.rangeBar, TZ.Blue)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Arrow("<", TZ.Green) { vm.cycleAbility(-1) }
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(ability?.displayName ?: "-", color = TZ.Text, fontWeight = FontWeight.Black, fontSize = 15.sp)
                                Text(ability?.description ?: "", color = TZ.Dim, fontSize = 11.sp, textAlign = TextAlign.Center)
                            }
                            Arrow(">", TZ.Green) { vm.cycleAbility(1) }
                        }
                    }
                }
                if (isHost) {
                    TzButton(
                        "START MATCH", { vm.startMatch() }, Modifier.fillMaxWidth(),
                        color = TZ.Green, enabled = allReady && rosterOk && !anyMock, height = 60.dp
                    )
                } else {
                    val ready = me?.ready == true
                    TzButton(
                        if (ready) "READY (tap to cancel)" else "READY", { vm.toggleReady() },
                        Modifier.fillMaxWidth(), color = TZ.Green, filled = !ready, height = 60.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun TeamToggle(team: Team, onSelect: (Team) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(50)).background(TZ.Panel).padding(4.dp)) {
        Team.values().forEach { t ->
            val sel = t == team
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (sel) TZ.team(t) else Color.Transparent)
                    .clickable { onSelect(t) }.padding(horizontal = 18.dp, vertical = 8.dp)
            ) { Text("TEAM ${t.name}", color = if (sel) Color.White else TZ.Dim, fontWeight = FontWeight.Black, fontSize = 12.sp) }
        }
    }
}

@Composable
private fun Arrow(label: String, color: Color = TZ.Orange, onClick: () -> Unit) {
    Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Text(label, color = color, fontSize = 24.sp, fontWeight = FontWeight.Black)
    }
}

@Composable
private fun StatBar(label: String, value: Float, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = TZ.Dim, fontSize = 10.sp, modifier = Modifier.width(34.dp))
        Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(TZ.PanelHi)) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(value.coerceIn(0.05f, 1f)).background(color))
        }
    }
}

@Composable
private fun CalibrationCard(onSkip: () -> Unit) {
    val t by rememberInfiniteTransition(label = "fig8").animateFloat(
        0f, (2 * PI).toFloat(), infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart), label = "t"
    )
    Panel(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(56.dp)) {
                val a = size.width * 0.46f; val cx = size.width / 2; val cy = size.height / 2
                fun pt(p: Float): Offset { val d = 1f + sin(p) * sin(p); return Offset(cx + a * cos(p) / d, cy + a * sin(p) * cos(p) / d) }
                val path = Path()
                for (i in 0..100) { val o = pt(i * 2f * PI.toFloat() / 100f); if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
                drawPath(path, TZ.Yellow.copy(alpha = 0.4f), style = Stroke(3f, cap = StrokeCap.Round))
                drawCircle(TZ.Yellow, 6f, pt(t))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("COMPASS CALIBRATION", color = TZ.Yellow, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text("Match se pehle phone ko figure-8 me ghumao (aim accurate hoga).", color = TZ.Dim, fontSize = 12.sp)
            }
            Text("SKIP", color = TZ.Dim, modifier = Modifier.clickable { onSkip() }.padding(8.dp), fontSize = 12.sp)
        }
    }
}

// ------------------------------------------------------------------ host match settings
@Composable
private fun ModePanel(vm: GameViewModel, cfg: ModeConfig, isHost: Boolean) {
    val usesZone = cfg.mode == GameMode.BATTLE_ROYALE || (cfg.lootEnabled && cfg.mode != GameMode.TRAINING)
    Panel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("MATCH SETTINGS" + if (isHost) "" else " (host chunta hai)", color = TZ.Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            // format: 1v1 / 2v2 / custom (any team sizes - friends and enemies join by code)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val teamMode = cfg.mode == GameMode.ELIMINATION || cfg.mode == GameMode.DEATHMATCH
                Chip("1 VS 1", teamMode && cfg.teamSize == 1, isHost, Modifier.weight(1f)) { vm.setFormat(1) }
                Chip("2 VS 2", teamMode && cfg.teamSize == 2, isHost, Modifier.weight(1f)) { vm.setFormat(2) }
                Chip("CUSTOM", teamMode && cfg.teamSize == 0, isHost, Modifier.weight(1f)) { vm.setFormat(0) }
            }
            // mode picker
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GameMode.values().forEach { m ->
                    Chip(
                        when (m) { GameMode.ELIMINATION -> "ELIMINATION"; GameMode.DEATHMATCH -> "DEATHMATCH"; GameMode.BATTLE_ROYALE -> "BATTLE ROYALE"; GameMode.TRAINING -> "TRAINING" },
                        cfg.mode == m, isHost, Modifier.weight(1f)
                    ) { vm.setMode(m) }
                }
            }
            Text(cfg.mode.blurb, color = TZ.Text, fontSize = 12.sp)
            // difficulty preset (scales the weapon hit circle)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("HIT", color = TZ.Dim, fontSize = 10.sp, modifier = Modifier.width(28.dp))
                Difficulty.values().forEach { d ->
                    Chip("${d.displayName.uppercase()} x${d.rScale}", cfg.difficulty == d, isHost, Modifier.weight(1f)) { vm.setDifficulty(d) }
                }
            }
            if (usesZone) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (cfg.mode == GameMode.BATTLE_ROYALE) "ZONE" else "LOOT AREA", color = TZ.Dim, fontSize = 10.sp, modifier = Modifier.width(60.dp))
                    Chip("-", false, isHost, Modifier.width(40.dp)) { vm.setZoneRadius(cfg.zoneRadiusM - 10) }
                    Text("${cfg.zoneRadiusM} m", color = TZ.Text, fontWeight = FontWeight.Black, fontSize = 14.sp)
                    Chip("+", false, isHost, Modifier.width(40.dp)) { vm.setZoneRadius(cfg.zoneRadiusM + 10) }
                    Spacer(Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val custom = cfg.zoneCentreLat != 0.0 || cfg.zoneCentreLng != 0.0
                    Chip(if (custom) "CENTRE: SET (tap = re-set here)" else "SET CENTRE HERE", custom, isHost, Modifier.weight(1f)) { vm.setZoneCentreHere() }
                    if (custom) Chip("CLEAR", false, isHost, Modifier.width(64.dp)) { vm.clearZoneCentre() }
                }
                if (!(cfg.zoneCentreLat != 0.0 || cfg.zoneCentreLng != 0.0)) {
                    Text("Centre = host ki position match start par", color = TZ.Dim, fontSize = 10.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (cfg.mode != GameMode.TRAINING) {
                    Chip(if (cfg.lootEnabled) "LOOT: ON" else "LOOT: OFF", cfg.lootEnabled, isHost, Modifier.weight(1f)) { vm.setLoot(!cfg.lootEnabled) }
                }
                if (cfg.mode == GameMode.BATTLE_ROYALE) {
                    Chip(if (cfg.brSolo) "SOLO" else "SQUADS (teams)", cfg.brSolo, isHost, Modifier.weight(1f)) { vm.setBrSolo(!cfg.brSolo) }
                }
                if (cfg.mode == GameMode.TRAINING) {
                    Chip(if (cfg.dummyWalks) "DUMMY: WALKS" else "DUMMY: STANDS", cfg.dummyWalks, isHost, Modifier.weight(1f)) { vm.setDummyWalks(!cfg.dummyWalks) }
                }
            }
        }
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier.clip(shape)
            .background(if (selected) TZ.Orange else TZ.PanelHi)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, color = if (selected) Color.Black else if (enabled) TZ.Text else TZ.Dim,
            fontSize = 9.sp, fontWeight = FontWeight.Black, maxLines = 1, textAlign = TextAlign.Center
        )
    }
}
