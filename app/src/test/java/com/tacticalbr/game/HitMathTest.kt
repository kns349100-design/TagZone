package com.tacticalbr.game

import com.tacticalbr.game.core.GpsFilter
import com.tacticalbr.game.core.HitConst
import com.tacticalbr.game.core.RecoilModel
import com.tacticalbr.game.core.Stance
import com.tacticalbr.game.core.damageWithFalloff
import com.tacticalbr.game.core.deadReckon
import com.tacticalbr.game.core.evaluateHit
import com.tacticalbr.game.core.hitRadius
import com.tacticalbr.game.core.stanceOf
import com.tacticalbr.game.location.destinationPoint
import com.tacticalbr.game.location.haversineMeters
import com.tacticalbr.game.model.WeaponType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.asin
import kotlin.random.Random

/** Table tests for the hit-circle maths. Shooter S stands at Pune, aims at theta = 0 (north). */
class HitMathTest {

    private val sLat = 18.5204
    private val sLng = 73.8567

    /** Victim at [dist] metres from S whose perpendicular distance from the ray is exactly [missM]. */
    private fun victimWithMiss(dist: Double, missM: Double, theta: Double = 0.0) =
        destinationPoint(sLat, sLng, theta + Math.toDegrees(asin(missM / dist)), dist)

    private val ak = WeaponType.AK47
    private val r5 = hitRadius(ak.rWeapon, 1.0, Stance.STILL, 0.0, 0.0)

    @Test fun radiusBaseValuesAreTheSpecValues() {
        assertEquals(5.0, hitRadius(WeaponType.AK47.rWeapon, 1.0, Stance.STILL, 0.0, 0.0), 1e-9)
        assertEquals(3.5, hitRadius(WeaponType.AWM.rWeapon, 1.0, Stance.STILL, 0.0, 0.0), 1e-9)
        assertEquals(5.0, hitRadius(WeaponType.M4A1.rWeapon, 1.0, Stance.STILL, 0.0, 0.0), 1e-9)
        assertEquals(6.0, hitRadius(WeaponType.MP40.rWeapon, 1.0, Stance.STILL, 0.0, 0.0), 1e-9)
        assertEquals(8.0, hitRadius(WeaponType.M1887.rWeapon, 1.0, Stance.STILL, 0.0, 0.0), 1e-9)
    }

    @Test fun stanceAndDifficultyScaleTheRadius() {
        assertEquals(6.5, hitRadius(5.0, 1.0, Stance.MOVING, 0.0, 0.0), 1e-9)
        assertEquals(3.5, hitRadius(5.0, 1.0, Stance.ADS, 0.0, 0.0), 1e-9)
        assertEquals(8.0, hitRadius(5.0, 1.6, Stance.STILL, 0.0, 0.0), 1e-9)   // Easy
        assertEquals(3.0, hitRadius(5.0, 0.6, Stance.STILL, 0.0, 0.0), 1e-9)   // Hard
        assertEquals(Stance.MOVING, stanceOf(moving = true, ads = true))
        assertEquals(Stance.ADS, stanceOf(moving = false, ads = true))
        assertEquals(Stance.STILL, stanceOf(moving = false, ads = false))
    }

    @Test fun radiusIsClamped() {
        assertEquals(2.0, hitRadius(1.0, 0.6, Stance.ADS, 0.0, 0.0), 1e-9)      // lower clamp
        assertEquals(12.0, hitRadius(8.0, 1.6, Stance.MOVING, 40.0, 40.0), 1e-9) // upper clamp
    }

    @Test fun straightHit() {
        val v = destinationPoint(sLat, sLng, 0.0, 20.0)
        val g = evaluateHit(sLat, sLng, 0.0, v.lat, v.lng, ak.rangeM, r5)
        assertTrue(g.hit); assertTrue(g.inFront)
        assertEquals(20.0, g.distance, 0.01)
        assertEquals(0.0, g.missMeters, 0.01)
    }

    @Test fun edgeHitJustInside() {
        val v = victimWithMiss(30.0, 4.99)
        val g = evaluateHit(sLat, sLng, 0.0, v.lat, v.lng, ak.rangeM, r5)
        assertTrue("miss=${g.missMeters}", g.hit)
        assertEquals(4.99, g.missMeters, 0.002)
    }

    @Test fun missByOneCentimetre() {
        val v = victimWithMiss(30.0, 5.01)
        val g = evaluateHit(sLat, sLng, 0.0, v.lat, v.lng, ak.rangeM, r5)
        assertFalse("miss=${g.missMeters}", g.hit)
        assertEquals(5.01, g.missMeters, 0.002)
    }

    @Test fun missWorksOnTheLeftSideToo() {
        val v = victimWithMiss(30.0, -5.01)
        assertFalse(evaluateHit(sLat, sLng, 0.0, v.lat, v.lng, ak.rangeM, r5).hit)
        val w = victimWithMiss(30.0, -4.99)
        assertTrue(evaluateHit(sLat, sLng, 0.0, w.lat, w.lng, ak.rangeM, r5).hit)
    }

    @Test fun victimBehindTheShooterIsAlwaysAMiss() {
        val behind = destinationPoint(sLat, sLng, 180.0, 5.0)
        val g = evaluateHit(sLat, sLng, 0.0, behind.lat, behind.lng, ak.rangeM, 12.0)
        assertFalse(g.hit); assertFalse(g.inFront)
        val side = destinationPoint(sLat, sLng, 90.0, 5.0)       // exactly 90 deg -> miss
        assertFalse(evaluateHit(sLat, sLng, 0.0, side.lat, side.lng, ak.rangeM, 12.0).hit)
    }

    @Test fun beyondRangeIsAMissUnlessAds() {
        val v = destinationPoint(sLat, sLng, 0.0, 55.0)
        assertFalse(evaluateHit(sLat, sLng, 0.0, v.lat, v.lng, ak.rangeM, r5).hit)
        val adsRange = ak.rangeM * HitConst.ADS_RANGE_FACTOR       // 57.5 m
        assertTrue(evaluateHit(sLat, sLng, 0.0, v.lat, v.lng, adsRange, r5).hit)
    }

    @Test fun poorGpsAccuracyInflatesTheCircle() {
        val bad = hitRadius(5.0, 1.0, Stance.STILL, 8.0, 8.0)     // 5 + 0.25*16 = 9
        assertEquals(9.0, bad, 1e-9)
        val v = victimWithMiss(25.0, 8.5)
        assertFalse(evaluateHit(sLat, sLng, 0.0, v.lat, v.lng, ak.rangeM, r5).hit)
        assertTrue(evaluateHit(sLat, sLng, 0.0, v.lat, v.lng, ak.rangeM, bad).hit)
    }

    @Test fun movingVictimUsesDeadReckoning() {
        val v0 = destinationPoint(sLat, sLng, 0.0, 30.0)
        // fresh (<= 1 s): position unchanged
        val fresh = deadReckon(v0.lat, v0.lng, 2.0, 90.0, 800L)
        assertNotNull(fresh)
        assertEquals(0.0, haversineMeters(v0.lat, v0.lng, fresh!!.lat, fresh.lng), 1e-6)
        // 2 s old at 2 m/s heading east -> 4 m further east
        val ext = deadReckon(v0.lat, v0.lng, 2.0, 90.0, 2000L)
        assertNotNull(ext)
        assertEquals(4.0, haversineMeters(v0.lat, v0.lng, ext!!.lat, ext.lng), 0.01)
        // older than 3 s: not hittable
        assertNull(deadReckon(v0.lat, v0.lng, 2.0, 90.0, 3001L))
        // the shot aimed at the OLD position misses the extrapolated one, the lead shot hits
        val old = evaluateHit(sLat, sLng, 0.0, ext.lat, ext.lng, ak.rangeM, 3.0)
        assertFalse(old.hit)
        val lead = evaluateHit(sLat, sLng, Math.toDegrees(Math.atan2(4.0, 30.0)), ext.lat, ext.lng, ak.rangeM, 3.0)
        assertTrue(lead.hit)
    }

    @Test fun falloffTable() {
        // AK: 25 dmg, 50 m. full to 25 m, linear to 60% (15) at 50 m
        assertEquals(25, damageWithFalloff(25, 0.0, 50.0))
        assertEquals(25, damageWithFalloff(25, 25.0, 50.0))
        assertEquals(20, damageWithFalloff(25, 37.5, 50.0))   // 80%
        assertEquals(15, damageWithFalloff(25, 50.0, 50.0))
        assertEquals(15, damageWithFalloff(25, 80.0, 50.0))
        // AWM: 90 dmg, 100 m
        assertEquals(90, damageWithFalloff(90, 50.0, 100.0))
        assertEquals(54, damageWithFalloff(90, 100.0, 100.0))
        assertTrue(damageWithFalloff(1, 100.0, 50.0) >= 1)
    }

    @Test fun recoilSpreadGrowsCapsAndDecays() {
        val m = RecoilModel(Random(7))
        val w = WeaponType.AK47
        var t = 1000L
        var last = 0f
        for (i in 0 until 40) { m.onShot(t, w); t += 20; last = m.spreadDeg }   // fast burst
        assertTrue(last <= w.maxSpreadDeg + 1e-4f)
        assertEquals(w.maxSpreadDeg.toDouble(), last.toDouble(), 1e-4)
        assertEquals(0.0, m.spreadAt(t + 5000, w).toDouble(), 1e-6)       // 9 deg/s * 5 s > 6 deg
        // sustained 120 ms fire stays well below the cap (decay eats most of each kick)
        val slow = RecoilModel(Random(7)); var u = 1000L
        for (i in 0 until 60) { slow.onShot(u, w); u += w.fireRateMs }
        assertTrue(slow.spreadDeg < 4.0f)
        val first = RecoilModel(Random(3)).onShot(10L, w)
        assertTrue(Math.abs(first) <= w.recoilKickDeg)
    }

    @Test fun gpsFilterWeightsByAccuracy() {
        val f = GpsFilter()
        f.update(18.0, 73.0, 5.0, 0L)
        // a very inaccurate fix barely moves the estimate
        val p = f.update(18.0002, 73.0, 60.0, 1000L)
        assertTrue(p.lat - 18.0 < 0.00002)
        // an accurate fix pulls it most of the way
        val q = GpsFilter()
        q.update(18.0, 73.0, 5.0, 0L)
        val r = q.update(18.00002, 73.0, 1.0, 1000L)
        assertTrue(r.lat - 18.0 > 0.000015)
        assertTrue(f.sigmaM > 0.0)
    }
}
