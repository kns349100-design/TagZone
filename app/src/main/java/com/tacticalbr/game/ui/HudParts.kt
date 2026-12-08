package com.tacticalbr.game.ui
import androidx.compose.ui.unit.dp

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import com.tacticalbr.game.location.bearingDegrees
import com.tacticalbr.game.location.haversineMeters
import com.tacticalbr.game.location.signedAngleDelta
import com.tacticalbr.game.model.LootItem
import com.tacticalbr.game.model.LootType
import com.tacticalbr.game.model.ModeConfig
import com.tacticalbr.game.model.Player
import com.tacticalbr.game.model.PlayerState
import com.tacticalbr.game.model.ServerPacket
import com.tacticalbr.game.viewmodel.isEnemyOf
import com.tacticalbr.game.viewmodel.sameSide
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private const val RADAR_MAX_M = 40f
private val RADAR_RINGS = listOf(10f, 20f, 40f)

/** Teammates seen from my live GPS position; used by radar, compass and squad list. */
data class Mate(val player: Player, val distance: Float, val bearing: Float)

fun mates(
    me: Player?, players: List<Player>, lat: Double, lng: Double, hasFix: Boolean,
    cfg: ModeConfig = ModeConfig()
): List<Mate> {
    if (me == null || !hasFix) return emptyList()
    return players
        .filter { it.id != me.id && !it.isDummy && sameSide(cfg, me, it) && it.state != PlayerState.DEAD && it.hasFix }
        .map { Mate(it, haversineMeters(lat, lng, it.lat, it.lng).toFloat(), bearingDegrees(lat, lng, it.lat, it.lng)) }
}

/** Enemies as seen from (lat,lng): used for Training dummy, Debug HUD and the spectator radar. */
fun foes(cfg: ModeConfig, me: Player?, players: List<Player>, lat: Double, lng: Double, hasFix: Boolean): List<Mate> {
    if (me == null || !hasFix) return emptyList()
    return players
        .filter { isEnemyOf(cfg, me, it) && it.state == PlayerState.ALIVE && it.hasFix }
        .map { Mate(it, haversineMeters(lat, lng, it.lat, it.lng).toFloat(), bearingDegrees(lat, lng, it.lat, it.lng)) }
}

/** A loot item on the minimap: distance/bearing from me. */
data class LootMark(val kind: LootType, val distance: Float, val bearing: Float)

fun lootMarks(loot: List<LootItem>, lat: Double, lng: Double, hasFix: Boolean): List<LootMark> {
    if (!hasFix) return emptyList()
    return loot.map {
        LootMark(it.kind, haversineMeters(lat, lng, it.lat, it.lng).toFloat(), bearingDegrees(lat, lng, it.lat, it.lng))
    }
}

/** The safe zone circle relative to me. */
data class ZoneRing(val centreDistance: Float, val centreBearing: Float, val radius: Float)

fun zoneRing(z: ServerPacket.ZoneState?, lat: Double, lng: Double, hasFix: Boolean): ZoneRing? {
    if (z == null || !hasFix) return null
    return ZoneRing(
        haversineMeters(lat, lng, z.centreLat, z.centreLng).toFloat(),
        bearingDegrees(lat, lng, z.centreLat, z.centreLng), z.radiusM
    )
}

private fun lootColor(k: LootType): Color = when (k) {
    LootType.MEDKIT -> TZ.Green
    LootType.ARMOR -> TZ.Blue
    LootType.AMMO -> TZ.Yellow
    LootType.WEAPON_CRATE -> TZ.Orange
}

@Composable
fun Minimap(
    mates: List<Mate>,
    azimuth: Float,
    modifier: Modifier = Modifier,
    foes: List<Mate> = emptyList(),
    loot: List<LootMark> = emptyList(),
    zone: ZoneRing? = null
) {
    val tm = rememberTextMeasurer()
    val blink by rememberInfiniteTransition(label = "radar").animateFloat(
        1f, 0.15f, infiniteRepeatable(tween(450, easing = LinearEasing), RepeatMode.Reverse), label = "blink"
    )
    val style = TextStyle(color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Black)
    Canvas(modifier) {
        val c = center
        val radius = size.minDimension / 2f - 3.dp.toPx()
        drawCircle(Color(0xCC07100C), radius, c)
        // Orange FOV cone (you look "up"; the world rotates).
        drawArc(
            brush = Brush.radialGradient(listOf(TZ.Orange.copy(alpha = 0.45f), TZ.Orange.copy(alpha = 0.03f)), c, radius),
            startAngle = -90f - 30f, sweepAngle = 60f, useCenter = true,
            topLeft = Offset(c.x - radius, c.y - radius), size = Size(radius * 2, radius * 2), style = Fill
        )
        rotate(-azimuth, c) {
            RADAR_RINGS.forEach { m ->
                drawCircle(Color.White.copy(alpha = 0.22f), radius * (m / RADAR_MAX_M), c, style = Stroke(1.dp.toPx()))
            }
            drawLine(Color.White.copy(alpha = 0.15f), Offset(c.x, c.y - radius), Offset(c.x, c.y + radius), 1.dp.toPx())
            drawLine(Color.White.copy(alpha = 0.15f), Offset(c.x - radius, c.y), Offset(c.x + radius, c.y), 1.dp.toPx())
            drawLine(TZ.Orange, Offset(c.x, c.y - radius), Offset(c.x, c.y - radius + 9.dp.toPx()), 3.dp.toPx(), StrokeCap.Round)
        }
        drawCircle(Color.White.copy(alpha = 0.7f), radius, c, style = Stroke(1.5.dp.toPx()))

        // Safe zone ring (clipped to the radar) + an arrow on the rim pointing to its centre.
        if (zone != null) {
            val zr = Math.toRadians((zone.centreBearing - azimuth).toDouble()).toFloat()
            val zd = zone.centreDistance / RADAR_MAX_M * radius
            val zc = Offset(c.x + sin(zr) * zd, c.y - cos(zr) * zd)
            val clip = Path().apply { addOval(Rect(c.x - radius, c.y - radius, c.x + radius, c.y + radius)) }
            clipPath(clip) {
                drawCircle(TZ.Cyan.copy(alpha = 0.9f), zone.radius / RADAR_MAX_M * radius, zc, style = Stroke(2.dp.toPx()))
            }
            if (zone.centreDistance > RADAR_MAX_M * 0.6f) {
                val ar = radius - 7.dp.toPx()
                val ap = Offset(c.x + sin(zr) * ar, c.y - cos(zr) * ar)
                drawCircle(TZ.Cyan, 4.dp.toPx(), ap)
            }
        }
        loot.forEach { l ->
            if (l.distance <= RADAR_MAX_M) {
                val rel = Math.toRadians((l.bearing - azimuth).toDouble()).toFloat()
                val r = radius * (l.distance / RADAR_MAX_M)
                val pos = Offset(c.x + sin(rel) * r, c.y - cos(rel) * r)
                val s = 3.5.dp.toPx()
                drawRect(lootColor(l.kind), Offset(pos.x - s, pos.y - s), Size(s * 2, s * 2))
            }
        }
        foes.forEach { f ->
            val rel = Math.toRadians((f.bearing - azimuth).toDouble()).toFloat()
            val r = radius * (min(f.distance, RADAR_MAX_M) / RADAR_MAX_M) * (if (f.distance > RADAR_MAX_M) 0.92f else 1f)
            val pos = Offset(c.x + sin(rel) * r, c.y - cos(rel) * r)
            val d = 5.dp.toPx()
            val diamond = Path().apply {
                moveTo(pos.x, pos.y - d); lineTo(pos.x + d, pos.y); lineTo(pos.x, pos.y + d); lineTo(pos.x - d, pos.y); close()
            }
            drawPath(diamond, TZ.Red)
        }
        mates.forEach { m ->
            val rel = Math.toRadians((m.bearing - azimuth).toDouble()).toFloat()
            val r = radius * (min(m.distance, RADAR_MAX_M) / RADAR_MAX_M) * (if (m.distance > RADAR_MAX_M) 0.92f else 1f)
            val pos = Offset(c.x + sin(rel) * r, c.y - cos(rel) * r)
            val knocked = m.player.state == PlayerState.KNOCKED
            if (m.player.isPinged) {
                drawCircle(TZ.Yellow.copy(alpha = blink), 9.dp.toPx(), pos, style = Stroke(2.dp.toPx()))
            }
            if (knocked) {
                val arm = 5.dp.toPx(); val col = TZ.Red.copy(alpha = blink)
                drawLine(col, Offset(pos.x - arm, pos.y), Offset(pos.x + arm, pos.y), 3.dp.toPx(), StrokeCap.Round)
                drawLine(col, Offset(pos.x, pos.y - arm), Offset(pos.x, pos.y + arm), 3.dp.toPx(), StrokeCap.Round)
            } else {
                drawCircle(TZ.Blue, 6.dp.toPx(), pos)
                val layout = tm.measure(m.player.name.take(1).uppercase(), style)
                drawText(layout, topLeft = Offset(pos.x - layout.size.width / 2f, pos.y - layout.size.height / 2f))
            }
        }
        // Self arrow.
        val self = Path().apply {
            moveTo(c.x, c.y - 8.dp.toPx()); lineTo(c.x - 5.dp.toPx(), c.y + 6.dp.toPx())
            lineTo(c.x, c.y + 3.dp.toPx()); lineTo(c.x + 5.dp.toPx(), c.y + 6.dp.toPx()); close()
        }
        drawPath(self, Color.White)
    }
}

private fun cardinal(deg: Int): String? = when (((deg % 360) + 360) % 360) {
    0 -> "N"; 45 -> "NE"; 90 -> "E"; 135 -> "SE"; 180 -> "S"; 225 -> "SW"; 270 -> "W"; 315 -> "NW"; else -> null
}

@Composable
fun CompassBar(azimuth: Float, mates: List<Mate>, modifier: Modifier = Modifier) {
    val tm = rememberTextMeasurer()
    val label = TextStyle(color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    val north = TextStyle(color = TZ.Orange, fontSize = 12.sp, fontWeight = FontWeight.Black)
    Canvas(modifier) {
        val span = 60f
        val half = size.width / 2f
        drawRect(Color(0x99000000), size = size)
        fun xOf(deg: Float) = half + signedAngleDelta(azimuth, deg) / span * half
        var d = 0
        while (d < 360) {
            val delta = signedAngleDelta(azimuth, d.toFloat())
            if (delta >= -span && delta <= span) {
                val x = xOf(d.toFloat())
                val major = d % 15 == 0
                drawLine(Color.White.copy(alpha = if (major) 0.9f else 0.45f), Offset(x, 0f),
                    Offset(x, if (major) size.height * 0.38f else size.height * 0.22f), 1.dp.toPx())
                cardinal(d)?.let {
                    val l = tm.measure(it, if (it == "N") north else label)
                    drawText(l, topLeft = Offset(x - l.size.width / 2f, size.height * 0.42f))
                }
            }
            d += 5
        }
        mates.forEach { m ->
            val delta = signedAngleDelta(azimuth, m.bearing)
            if (delta >= -span && delta <= span) {
                val x = xOf(m.bearing)
                val col = if (m.player.state == PlayerState.KNOCKED) TZ.Red else TZ.Blue
                val p = Path().apply {
                    moveTo(x, size.height - 2.dp.toPx())
                    lineTo(x - 5.dp.toPx(), size.height - 10.dp.toPx()); lineTo(x + 5.dp.toPx(), size.height - 10.dp.toPx()); close()
                }
                drawPath(p, col)
            }
        }
        // Heading marker.
        val tri = Path().apply {
            moveTo(half, size.height); lineTo(half - 5.dp.toPx(), size.height - 8.dp.toPx())
            lineTo(half + 5.dp.toPx(), size.height - 8.dp.toPx()); close()
        }
        drawPath(tri, TZ.Orange)
    }
}

/** 4 crosshair ticks with a centre gap. [spread] widens it (fire kick). */
fun DrawScope.drawCrosshair(center: Offset, color: Color, gap: Float, len: Float, stroke: Float) {
    drawLine(color, Offset(center.x - gap - len, center.y), Offset(center.x - gap, center.y), stroke, StrokeCap.Round)
    drawLine(color, Offset(center.x + gap, center.y), Offset(center.x + gap + len, center.y), stroke, StrokeCap.Round)
    drawLine(color, Offset(center.x, center.y - gap - len), Offset(center.x, center.y - gap), stroke, StrokeCap.Round)
    drawLine(color, Offset(center.x, center.y + gap), Offset(center.x, center.y + gap + len), stroke, StrokeCap.Round)
    drawCircle(color, stroke, center)
}

/** Helper for HUD ring progress (clockwise from top). */
fun DrawScope.drawRing(center: Offset, radius: Float, progress: Float, color: Color, track: Color, stroke: Float) {
    drawCircle(track, radius, center, style = Stroke(stroke))
    drawArc(
        color, -90f, 360f * progress.coerceIn(0f, 1f), false,
        Offset(center.x - radius, center.y - radius), Size(radius * 2, radius * 2),
        style = Stroke(stroke, cap = StrokeCap.Round)
    )
}

@Suppress("unused")
private val keepPi = PI
