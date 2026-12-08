package com.tacticalbr.game

import com.tacticalbr.game.core.ZonePlan
import com.tacticalbr.game.core.distanceToZoneEdge
import com.tacticalbr.game.core.isOutsideZone
import com.tacticalbr.game.location.haversineMeters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ZonePlanTest {

    private val lat = 18.5204
    private val lng = 73.8567
    private val plan = ZonePlan.generate(lat, lng, 120.0, Random(42))

    @Test fun fourPhasesEachShrinkTo60Percent() {
        assertEquals(4, plan.phases.size)
        var r = 120.0
        for (ph in plan.phases) {
            assertEquals(r, ph.fromR, 1e-9)
            assertEquals(r * 0.6, ph.toR, 1e-9)
            r *= 0.6
        }
    }

    @Test fun nextCircleAlwaysLiesInsideThePreviousOne() {
        for (seed in 1..50) {
            val p = ZonePlan.generate(lat, lng, 300.0, Random(seed))
            for (ph in p.phases) {
                val off = haversineMeters(ph.fromLat, ph.fromLng, ph.toLat, ph.toLng)
                assertTrue("seed $seed offset $off", off + ph.toR <= ph.fromR + 0.01)
            }
        }
    }

    @Test fun waitThenShrinkTimeline() {
        val s0 = plan.stateAt(0L)
        assertEquals(1, s0.phase); assertFalse(s0.shrinking)
        assertEquals(60, s0.secondsToShrink); assertEquals(120.0, s0.radiusM, 1e-9)
        assertEquals(2, s0.damagePerSec)
        assertEquals(1, plan.stateAt(59_001L).secondsToShrink)
        val mid = plan.stateAt(60_000L + 22_500L)                    // halfway through the shrink
        assertTrue(mid.shrinking)
        assertEquals((120.0 + 72.0) / 2.0, mid.radiusM, 1e-6)
        assertEquals(72.0, mid.nextRadiusM, 1e-9)
        val p2 = plan.stateAt(105_000L)                              // phase 2 starts at the shrunk radius
        assertEquals(2, p2.phase); assertEquals(72.0, p2.radiusM, 1e-6); assertEquals(4, p2.damagePerSec)
        assertEquals(6, plan.stateAt(2 * 105_000L).damagePerSec)
        assertEquals(8, plan.stateAt(3 * 105_000L).damagePerSec)
    }

    @Test fun zoneStaysFinalAfterTheLastPhase() {
        val end = plan.stateAt(10 * 105_000L)
        assertEquals(4, end.phase); assertFalse(end.shrinking)
        assertEquals(120.0 * 0.6 * 0.6 * 0.6 * 0.6, end.radiusM, 1e-6)
        assertEquals(8, end.damagePerSec)
    }

    @Test fun outsideDetection() {
        val s = plan.stateAt(0L)
        assertFalse(isOutsideZone(lat, lng, s))
        val far = com.tacticalbr.game.location.destinationPoint(lat, lng, 10.0, 130.0)
        assertTrue(isOutsideZone(far.lat, far.lng, s))
        assertEquals(-10.0, distanceToZoneEdge(far.lat, far.lng, s), 0.05)
    }
}
