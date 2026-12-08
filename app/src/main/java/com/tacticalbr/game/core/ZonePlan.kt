package com.tacticalbr.game.core

import com.tacticalbr.game.location.GeoPoint
import com.tacticalbr.game.location.destinationPoint
import com.tacticalbr.game.location.haversineMeters
import kotlin.math.sqrt
import kotlin.random.Random

/** One zone phase: wait, then the circle shrinks from (from*) to (to*). */
data class ZonePhase(
    val fromLat: Double, val fromLng: Double, val fromR: Double,
    val toLat: Double, val toLng: Double, val toR: Double
)

data class ZoneSnapshot(
    val centreLat: Double,
    val centreLng: Double,
    val radiusM: Double,
    /** radius the current phase is shrinking to (== radiusM once finished) */
    val nextRadiusM: Double,
    /** 1..phaseCount */
    val phase: Int,
    val secondsToShrink: Int,
    val shrinking: Boolean,
    val damagePerSec: Int
)

/**
 * Battle-royale safe zone. Phase k (1-based): wait [waitMs], then shrink for [shrinkMs] to 60% of
 * the radius. The next circle always lies fully inside the previous one (so its centre is inside
 * the old circle). Damage per second outside: 2/4/6/8 by phase.
 */
class ZonePlan(
    val phases: List<ZonePhase>,
    val waitMs: Long = WAIT_MS,
    val shrinkMs: Long = SHRINK_MS
) {
    companion object {
        const val WAIT_MS = 60_000L
        const val SHRINK_MS = 45_000L
        const val PHASE_COUNT = 4
        const val SHRINK_FACTOR = 0.6
        private val DPS = intArrayOf(2, 4, 6, 8)

        fun damageForPhase(phase: Int): Int = DPS[(phase - 1).coerceIn(0, DPS.size - 1)]

        fun generate(
            centreLat: Double, centreLng: Double, radiusM: Double, random: Random,
            phaseCount: Int = PHASE_COUNT, shrinkFactor: Double = SHRINK_FACTOR
        ): ZonePlan {
            val list = ArrayList<ZonePhase>()
            var cLat = centreLat; var cLng = centreLng; var r = radiusM
            for (i in 0 until phaseCount) {
                val nr = r * shrinkFactor
                val maxOffset = r - nr
                // uniform inside the disc of radius maxOffset
                val off = maxOffset * sqrt(random.nextDouble())
                val brg = random.nextDouble() * 360.0
                val np: GeoPoint = destinationPoint(cLat, cLng, brg, off)
                list.add(ZonePhase(cLat, cLng, r, np.lat, np.lng, nr))
                cLat = np.lat; cLng = np.lng; r = nr
            }
            return ZonePlan(list)
        }
    }

    private val cycleMs: Long get() = waitMs + shrinkMs

    /** Zone state [elapsedMs] after the match started (clamped at 0). */
    fun stateAt(elapsedMs: Long): ZoneSnapshot {
        val t = if (elapsedMs < 0L) 0L else elapsedMs
        val idx = (t / cycleMs).toInt()
        if (idx >= phases.size) {
            val last = phases.last()
            return ZoneSnapshot(last.toLat, last.toLng, last.toR, last.toR, phases.size, 0, false,
                damageForPhase(phases.size))
        }
        val ph = phases[idx]
        val u = t - idx * cycleMs
        return if (u < waitMs) {
            ZoneSnapshot(ph.fromLat, ph.fromLng, ph.fromR, ph.toR, idx + 1,
                ((waitMs - u + 999L) / 1000L).toInt(), false, damageForPhase(idx + 1))
        } else {
            val f = (u - waitMs).toDouble() / shrinkMs.toDouble()
            ZoneSnapshot(
                ph.fromLat + (ph.toLat - ph.fromLat) * f,
                ph.fromLng + (ph.toLng - ph.fromLng) * f,
                ph.fromR + (ph.toR - ph.fromR) * f,
                ph.toR, idx + 1, 0, true, damageForPhase(idx + 1)
            )
        }
    }
}

/** Positive = metres inside the zone edge, negative = metres outside. */
fun distanceToZoneEdge(lat: Double, lng: Double, z: ZoneSnapshot): Double =
    z.radiusM - haversineMeters(z.centreLat, z.centreLng, lat, lng)

fun isOutsideZone(lat: Double, lng: Double, z: ZoneSnapshot): Boolean = distanceToZoneEdge(lat, lng, z) < 0.0
