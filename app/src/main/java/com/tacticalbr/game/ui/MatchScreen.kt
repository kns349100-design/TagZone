package com.tacticalbr.game.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tacticalbr.game.hud.FeedEntry
import com.tacticalbr.game.location.bearingDegrees
import com.tacticalbr.game.location.signedAngleDelta
import com.tacticalbr.game.model.AbilityType
import com.tacticalbr.game.model.GameMode
import com.tacticalbr.game.model.ModeConfig
import com.tacticalbr.game.model.Player
import com.tacticalbr.game.model.PlayerState
import com.tacticalbr.game.model.ServerPacket
import com.tacticalbr.game.model.Team
import com.tacticalbr.game.model.UiGripMode
import com.tacticalbr.game.viewmodel.GameViewModel
import com.tacticalbr.game.viewmodel.sameSide
import kotlin.math.abs

/**
 * MATCH screen. The whole screen is the trigger: touch = fire (hold = auto), dragging while
 * touching trims the aim a little (+-10 deg) and never cancels fire. No on-screen buttons.
 * Tilted toward face = full HUD, upright/forward = dim Gun Mode HUD (HP, ammo, ability).
 * When dead (Deathmatch / Battle Royale) a touch cycles the spectated player.
 */
@Composable
fun MatchScreen(vm: GameViewModel) {
    val gs by vm.gameState.collectAsStateWithLifecycle()
    val me by vm.me.collectAsStateWithLifecycle()
    val az by vm.azimuth.collectAsStateWithLifecycle()
    val loc by vm.myLocation.collectAsStateWithLifecycle()
    val hasFix by vm.hasFix.collectAsStateWithLifecycle()
    val accuracy by vm.accuracyM.collectAsStateWithLifecycle()
    val ammo by vm.ammo.collectAsStateWithLifecycle()
    val spare by vm.spare.collectAsStateWithLifecycle()
    val reload by vm.reloadProgress.collectAsStateWithLifecycle()
    val cd by vm.abilityCooldownSec.collectAsStateWithLifecycle()
    val hit by vm.hud.hitMarker.collectAsStateWithLifecycle()
    val dmg by vm.hud.damage.collectAsStateWithLifecycle()
    val banner by vm.hud.banner.collectAsStateWithLifecycle()
    val feed by vm.hud.feed.collectAsStateWithLifecycle()
    val hitResult by vm.hud.hitResult.collectAsStateWithLifecycle()
    val lootUi by vm.hud.loot.collectAsStateWithLifecycle()
    val scoped by vm.hud.scoped.collectAsStateWithLifecycle()
    val revive by vm.reviveProgress.collectAsStateWithLifecycle()
    val trim by vm.aimTrim.collectAsStateWithLifecycle()
    val nearby by vm.nearbyKnocked.collectAsStateWithLifecycle()
    val connected by vm.isConnected.collectAsStateWithLifecycle()
    val countdown by vm.countdown.collectAsStateWithLifecycle()
    val spread by vm.spread.collectAsStateWithLifecycle()
    val zone by vm.zone.collectAsStateWithLifecycle()
    val zoneEdge by vm.zoneEdgeM.collectAsStateWithLifecycle()
    val debug by vm.debugHud.collectAsStateWithLifecycle()
    val mock by vm.mockLocation.collectAsStateWithLifecycle()
    val spectate by vm.spectateTarget.collectAsStateWithLifecycle()

    val cfg: ModeConfig = gs?.config ?: ModeConfig()
    val players = gs?.players.orEmpty()
    val self = me
    val mateList = remember(self, players, loc, hasFix, cfg) { mates(self, players, loc.first, loc.second, hasFix, cfg) }
    val foeList = remember(self, players, loc, hasFix, cfg, debug) {
        if (cfg.mode == GameMode.TRAINING || debug) foes(cfg, self, players, loc.first, loc.second, hasFix) else emptyList()
    }
    val lootList = remember(gs?.loot, loc, hasFix) { lootMarks(gs?.loot.orEmpty(), loc.first, loc.second, hasFix) }
    val ring = remember(zone, loc, hasFix) { zoneRing(zone, loc.first, loc.second, hasFix) }
    val knocked = self?.state == PlayerState.KNOCKED
    val dead = self?.state == PlayerState.DEAD
    val hp = self?.health ?: 0
    val ready = cd <= 0
    val outside = zoneEdge != null && (zoneEdge ?: 0f) < 0f

    val damageAlpha by animateFloatAsState(if (dmg != null) 1f else 0f, tween(if (dmg != null) 60 else 500), label = "dmgA")
    val lowPulse by rememberInfiniteTransition(label = "low").animateFloat(
        0.15f, 0.45f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "lowP"
    )

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    vm.input.fireDown()
                    try {
                        var held = true
                        while (held) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id }
                            if (ch == null || !ch.pressed) held = false
                            else {
                                vm.input.aimTrim((ch.position.x - down.position.x) * 0.04f)
                                ch.consume()
                            }
                        }
                    } finally {
                        vm.input.fireUp()
                    }
                }
            }
    ) {
        // ---------------- HUD layers
        RemoteHud(
            self, players, mateList, foeList, lootList, ring, az, ammo, spare, cd, feed, cfg, zone, zoneEdge,
            accuracy, hasFix
        )

        // ---------------- world overlay (crosshair, rings, markers)
        val tm = rememberTextMeasurer()
        val small = TextStyle(color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        val redSmall = TextStyle(color = TZ.Red, fontSize = 11.sp, fontWeight = FontWeight.Black)
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2f + trim / 10f * 60.dp.toPx(), size.height / 2f)
            // remote style: just a faint dot (you look at the target, not the phone); it widens with recoil
            val chColor = if (knocked || dead) Color.Transparent else Color.White.copy(alpha = 0.35f)
            drawCircle(chColor, 2.5.dp.toPx() + spread * 1.2.dp.toPx(), c, style = Stroke(1.2.dp.toPx()))
            if (scoped && !knocked && !dead) {
                drawCircle(TZ.Cyan.copy(alpha = 0.7f), 26.dp.toPx(), c, style = Stroke(1.5.dp.toPx()))
            }

            hit?.let {
                val col = if (it.knock) TZ.Red else Color.White
                val a = 9.dp.toPx(); val b = 20.dp.toPx()
                listOf(1f to 1f, 1f to -1f, -1f to 1f, -1f to -1f).forEach { (sx, sy) ->
                    drawLine(col, Offset(c.x + sx * a, c.y + sy * a), Offset(c.x + sx * b, c.y + sy * b), 3.dp.toPx(), StrokeCap.Round)
                }
            }
            reload?.let { drawRing(c, 38.dp.toPx(), it, TZ.Orange, Color.White.copy(alpha = 0.15f), 5.dp.toPx()) }
            if (nearby != null && revive > 0f) drawRing(c, 46.dp.toPx(), revive, TZ.Orange, Color.White.copy(alpha = 0.15f), 6.dp.toPx())
            lootUi?.let { drawRing(c, 54.dp.toPx(), it.progress, TZ.Green, Color.White.copy(alpha = 0.15f), 6.dp.toPx()) }

            // Red arc towards the shooter.
            dmg?.let {
                val rel = signedAngleDelta(az, it.fromBearing)
                val r = 78.dp.toPx()
                drawArc(
                    TZ.Red.copy(alpha = 0.9f), rel - 90f - 22f, 44f, false,
                    Offset(c.x - r, c.y - r), Size(r * 2, r * 2), style = Stroke(9.dp.toPx(), cap = StrokeCap.Round)
                )
            }
            // Revive: world marker for the downed teammate.
            nearby?.let { (t, dist) ->
                val brg = bearingDegrees(loc.first, loc.second, t.lat, t.lng)
                val rel = signedAngleDelta(az, brg)
                val x = (size.width / 2f + rel / 45f * size.width / 2f).coerceIn(48.dp.toPx(), size.width - 48.dp.toPx())
                val y = size.height * 0.30f
                val d = Path().apply {
                    moveTo(x, y - 12.dp.toPx()); lineTo(x + 9.dp.toPx(), y); lineTo(x, y + 12.dp.toPx()); lineTo(x - 9.dp.toPx(), y); close()
                }
                drawPath(d, TZ.Red)
                val l1 = tm.measure("${t.name.uppercase()} DOWN", redSmall)
                drawText(l1, topLeft = Offset(x - l1.size.width / 2f, y - 30.dp.toPx()))
                val l2 = tm.measure("%.1fm".format(dist), small)
                drawText(l2, topLeft = Offset(x - l2.size.width / 2f, y + 16.dp.toPx()))
            }
            // Vignettes: damage flash + low HP pulse + outside-the-zone tint.
            val zoneTint = if (outside && !dead) 0.35f else 0f
            val edge = Brush.radialGradient(
                0.55f to Color.Transparent,
                1f to TZ.Red.copy(alpha = (0.85f * damageAlpha + (if (hp in 1..24 && !knocked) lowPulse else 0f) + zoneTint).coerceAtMost(0.95f)),
                center = Offset(size.width / 2f, size.height / 2f), radius = size.maxDimension * 0.65f
            )
            drawRect(edge)
        }

        // ---------------- texts around the crosshair
        dmg?.let { Text("-${it.damage}", color = TZ.Red, fontSize = 22.sp, fontWeight = FontWeight.Black,
            modifier = Modifier.align(Alignment.Center).padding(end = 150.dp, bottom = 70.dp)) }
        hit?.let { Text("-${it.damage}", color = TZ.Yellow, fontSize = 24.sp, fontWeight = FontWeight.Black,
            modifier = Modifier.align(Alignment.Center).padding(start = 100.dp, bottom = 80.dp)) }
        banner?.let {
            Column(Modifier.align(Alignment.Center).padding(bottom = 150.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(it.title, color = TZ.Red, fontSize = 30.sp, fontWeight = FontWeight.Black)
                Text(it.sub, color = Color.White, fontSize = 13.sp)
            }
        }
        if (scoped && !knocked && !dead) {
            Text("SCOPED", color = TZ.Cyan, fontSize = 11.sp, fontWeight = FontWeight.Black,
                modifier = Modifier.align(Alignment.Center).padding(top = 76.dp))
        }
        lootUi?.let {
            Text("PICKING UP: ${it.label}", color = TZ.Green, fontSize = 13.sp, fontWeight = FontWeight.Black,
                modifier = Modifier.align(Alignment.Center).padding(top = 150.dp))
        }
        if (reload != null) {
            Column(Modifier.align(Alignment.Center).padding(top = 120.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("RELOADING...", color = TZ.Orange, fontSize = 18.sp, fontWeight = FontWeight.Black)
            }
        } else if (ammo <= 0 && !knocked && !dead) {
            Text("EMPTY - Phone ko neeche jhatko", color = TZ.Yellow, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center).padding(top = 110.dp))
        }
        if (nearby != null && !knocked) {
            Column(Modifier.align(Alignment.Center).padding(top = 120.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("HOLD ANYWHERE TO REVIVE", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Black)
                Text("${"%.1f".format(revive * 4f)}s / 4s   |   paas raho", color = TZ.Dim, fontSize = 11.sp)
            }
        }
        if (!knocked && !dead && hp in 1..39 && ready && self != null) {
            val tip = if (self.ability == AbilityType.MEDIC_AURA) "LOW HP - Medic Aura use karo (VOL +)" else "LOW HP - Ability ready (VOL +)"
            Text(tip, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp))
        }
        if (!connected) {
            Text("RECONNECTING...", color = TZ.Yellow, fontWeight = FontWeight.Black, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 76.dp))
        }
        if (mock) {
            Text("MOCK LOCATION ON - fake GPS band karo (hit nahi lagega)", color = TZ.Red, fontWeight = FontWeight.Black, fontSize = 12.sp,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 94.dp))
        }
        // Zone warning (visible in Gun Mode too).
        if (outside && !dead && zone != null) {
            Column(Modifier.align(Alignment.TopCenter).padding(top = 116.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("OUTSIDE ZONE  -${zone?.damagePerSec ?: 0} HP/s", color = TZ.Red, fontSize = 18.sp, fontWeight = FontWeight.Black)
                Text("${abs(zoneEdge ?: 0f).toInt()}m se bahar - zone ke andar bhaago", color = Color.White, fontSize = 11.sp)
            }
        }
        // Debug HUD: HitResult toast, e.g. "MISS 2.3m / R 5.0m, 24m".
        if (debug) {
            hitResult?.let {
                val t = if (it.missMeters < 0f) "MISS - no enemy ahead"
                else "${if (it.hit) "HIT" else "MISS"} ${"%.1f".format(it.missMeters)}m / R ${"%.1f".format(it.radius)}m, ${it.distance.toInt()}m"
                Text(t, color = if (it.hit) TZ.Green else TZ.Yellow, fontSize = 13.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Color(0xCC000000)).padding(horizontal = 10.dp, vertical = 4.dp))
            }
        }
        if (cfg.mode == GameMode.TRAINING) {
            Text("TRAINING - dummy radar me (VOL- = dummy yahan rakho)", color = TZ.Cyan, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 104.dp))
        }
        if (knocked && self != null) KnockedOverlay(self, mateList, az)
        if (dead && self != null) SpectatorOverlay(self, spectate, cfg, players, cfg.mode == GameMode.DEATHMATCH)
        countdown?.let { n ->
            Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (n > 0) "$n" else "GO!", color = if (n > 0) TZ.Orange else TZ.Green, fontSize = 96.sp, fontWeight = FontWeight.Black)
                    Text("Phone seedha pakdo, barrel (camera side) aage", color = Color.White, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun Chip(label: String, value: String, color: Color) {
    Column(
        Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xAA000000)).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, color = TZ.Dim, fontSize = 8.sp)
        Text(value, color = color, fontSize = 17.sp, fontWeight = FontWeight.Black)
    }
}

@Composable
private fun Bar(fraction: Float, color: Color) {
    Box(Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.15f))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(color))
    }
}

@Composable
private fun AbilityBadge(a: AbilityType?, cd: Int, active: Boolean, size: androidx.compose.ui.unit.Dp) {
    val ready = cd <= 0
    val color = if (active) TZ.Blue else if (ready) TZ.Green else TZ.Dim
    val glyph = when (a) { AbilityType.MEDIC_AURA -> "+"; AbilityType.KINETIC_VEST -> "S"; AbilityType.EMP_JAMMER -> "E"; AbilityType.HUNTER_PULSE -> "R"; null -> "?" }
    Box(Modifier.size(size).clip(CircleShape).background(Color(0xAA000000)).border(3.dp, color, CircleShape), contentAlignment = Alignment.Center) {
        Text(if (ready) glyph else "$cd", color = color, fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.Black)
    }
}

// ============================================================ REMOTE HUD
/**
 * Remote-style HUD: the phone is held like a TV remote and is NOT looked at. A black screen with
 * only a tiny radar, health, ammo and the ability dot. Everything else is vibration + sound.
 */
@Composable
private fun RemoteHud(
    self: Player?, players: List<Player>, mateList: List<Mate>, foeList: List<Mate>,
    lootList: List<LootMark>, ring: ZoneRing?, az: Float, ammo: Int, spare: Int, cd: Int,
    feed: List<FeedEntry>, cfg: ModeConfig, zone: ServerPacket.ZoneState?, zoneEdge: Float?,
    accuracy: Float, hasFix: Boolean
) {
    val alive = players.count { it.state == PlayerState.ALIVE && !it.isDummy }
    val hp = self?.health ?: 0
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.TopStart).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Minimap(mateList, az, Modifier.size(88.dp), foes = foeList, loot = lootList, zone = ring)
            val gpsCol = when { !hasFix -> TZ.Red; accuracy <= 8f -> TZ.Green; accuracy <= 20f -> TZ.Yellow; else -> TZ.Red }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(gpsCol))
                Spacer(Modifier.width(4.dp))
                Text(if (hasFix) "+-${accuracy.toInt()}m" else "no GPS", color = TZ.Dim, fontSize = 9.sp)
            }
        }
        Column(Modifier.align(Alignment.TopEnd).padding(12.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val line = if (cfg.mode == GameMode.DEATHMATCH) {
                val red = players.filter { it.team == Team.RED && !it.isDummy }.sumOf { it.kills }
                val blue = players.filter { it.team == Team.BLUE && !it.isDummy }.sumOf { it.kills }
                "RED $red : $blue BLUE  (to ${cfg.scoreLimit})"
            } else "ALIVE $alive  |  KILLS ${self?.kills ?: 0}"
            Text(line, color = TZ.Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            if (cfg.mode == GameMode.BATTLE_ROYALE && zone != null) {
                val state = if (zone.shrinking) "shrinking" else "shrink in ${zone.secondsToShrink}s"
                Text("ZONE ${zone.phase} - $state", color = TZ.Cyan, fontSize = 10.sp)
                zoneEdge?.let {
                    Text(if (it >= 0f) "edge ${it.toInt()}m" else "OUTSIDE ${abs(it).toInt()}m", color = if (it >= 0f) TZ.Green else TZ.Red,
                        fontSize = 10.sp, fontWeight = FontWeight.Black)
                }
            }
            feed.lastOrNull()?.let {
                Text(it.text, color = if (it.mine) TZ.Orange else TZ.Dim, fontSize = 10.sp, maxLines = 1)
            }
        }
        Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp, vertical = 14.dp).width(110.dp)) {
            Text("$hp", color = if (hp < 40) TZ.Red else Color.White, fontSize = 40.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
            Bar((self?.armor ?: 0) / 100f, TZ.Blue)
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(horizontal = 20.dp, vertical = 14.dp), horizontalAlignment = Alignment.End) {
            Text("$ammo", color = if (ammo == 0) TZ.Red else Color.White, fontSize = 40.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace)
            Text("${self?.weapon?.displayName ?: ""}  |  $spare", color = TZ.Dim, fontSize = 10.sp)
        }
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp)) { AbilityBadge(self?.ability, cd, self?.isShieldActive == true, 38.dp) }
    }
}

// ============================================================ KNOCKED
@Composable
private fun KnockedOverlay(me: Player, mates: List<Mate>, az: Float) {
    val pulse by rememberInfiniteTransition(label = "ko").animateFloat(
        0.35f, 0.9f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "koP"
    )
    val closest = mates.filter { it.player.state == PlayerState.ALIVE }.minByOrNull { it.distance }
    Box(
        Modifier.fillMaxSize().background(Brush.radialGradient(0.4f to Color.Transparent, 1f to TZ.Red.copy(alpha = pulse))),
        contentAlignment = Alignment.Center
    ) {
        // radar stays on while down
        Minimap(mates, az, Modifier.align(Alignment.TopStart).padding(12.dp).size(112.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("YOU ARE DOWN", color = TZ.Red, fontSize = 34.sp, fontWeight = FontWeight.Black)
            Box(Modifier.size(110.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    drawRing(center, 48.dp.toPx(), me.knockedTimeRemainingSec / 30f, TZ.Red, Color.White.copy(alpha = 0.12f), 7.dp.toPx())
                }
                Text("${me.knockedTimeRemainingSec}", color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.Black)
            }
            Text("Teammate ka intezaar karo", color = Color.White, fontSize = 13.sp)
            if (closest != null) {
                Text("${closest.player.name} aa raha hai - ${closest.distance.toInt()}m", color = Color.White, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp).clip(RoundedCornerShape(50)).background(Color(0x99000000)).padding(horizontal = 14.dp, vertical = 5.dp))
            }
            Text("FIRE DISABLED", color = TZ.Dim, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp), textAlign = TextAlign.Center)
        }
    }
}

// ============================================================ SPECTATOR (dead in Deathmatch / Battle Royale)
@Composable
private fun SpectatorOverlay(me: Player, target: Player?, cfg: ModeConfig, players: List<Player>, respawns: Boolean) {
    Box(Modifier.fillMaxSize().background(Color(0xCC000000))) {
        Column(Modifier.align(Alignment.TopCenter).padding(top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (respawns) "YOU DIED" else "YOU ARE OUT", color = TZ.Red, fontSize = 26.sp, fontWeight = FontWeight.Black)
            if (respawns && me.respawnInSec > 0) {
                Text("RESPAWN IN ${me.respawnInSec}s", color = TZ.Yellow, fontSize = 16.sp, fontWeight = FontWeight.Black)
            }
        }
        if (target != null) {
            val tMates = remember(target, players, cfg) { mates(target, players, target.lat, target.lng, target.hasFix, cfg) }
            val tFoes = remember(target, players, cfg) { foes(cfg, target, players, target.lat, target.lng, target.hasFix) }
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Minimap(tMates, target.azimuth, Modifier.size(190.dp), foes = tFoes)
                Text("SPECTATING ${target.name.uppercase()}", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black,
                    modifier = Modifier.padding(top = 6.dp))
                Text("HP ${target.health}  |  touch = next player", color = TZ.Dim, fontSize = 11.sp)
            }
        } else {
            Text("Koi aur player zinda nahi", color = TZ.Dim, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center))
        }
    }
}
