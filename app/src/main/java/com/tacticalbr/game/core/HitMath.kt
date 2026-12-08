package com.tacticalbr.game.core

import com.tacticalbr.game.location.GeoPoint
import com.tacticalbr.game.location.bearingDegreesD
import com.tacticalbr.game.location.destinationPoint
import com.tacticalbr.game.location.haversineMeters
import com.tacticalbr.game.location.signedAngleDeltaD
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** All tunable hit-circle constants in one place. */
object HitConst {
    const val R_MIN_M = 2.0
    const val R_MAX_M = 12.0
    const val ACCURACY_WEIGHT = 0.25
    const val MOVING_FACTOR = 1.3
    const val ADS_FACTOR = 0.7
    const val ADS_RANGE_FACTOR = 1.15
    const val MOVING_SPEED_MPS = 1.0
    /** Used when a phone has not reported an accuracy yet. */
    const val DEFAULT_ACCURACY_M = 5.0
    const val FRESH_POSITION_MS = 1000L
    const val MAX_EXTRAPOLATE_MS = 3000L
    const val MAX_SPEED_MPS = 12.0
    const val MAX_GOOD_ACCURACY_M = 40.0
    const val FALLOFF_START = 0.5
    const val FALLOFF_MIN_FACTOR = 0.6
}

enum class Stance(val factor: Double) {
    STILL(1.0), MOVING(HitConst.MOVING_FACTOR), ADS(HitConst.ADS_FACTOR)
}

/** Moving beats ADS (a walking player cannot really be scoped). */
fun stanceOf(moving: Boolean, ads: Boolean): Stance = when {
    moving -> Stance.MOVING
    ads -> Stance.ADS
    else -> Stance.STILL
}

/**
 * R = clamp(R_weapon * difficulty * stance + 0.25 * (accShooter + accVictim), 2 m, 12 m).
 * Accuracies <= 0 mean "unknown" and use [HitConst.DEFAULT_ACCURACY_M].
 */
fun hitRadius(
    rWeapon: Double,
    difficultyScale: Double,
    stance: Stance,
    accShooterM: Double,
    accVictimM: Double
): Double {
    val raw = rWeapon * difficultyScale * stance.factor +
        HitConst.ACCURACY_WEIGHT * (accShooterM + accVictimM)
    return raw.coerceIn(HitConst.R_MIN_M, HitConst.R_MAX_M)
}

fun accuracyOrDefault(accM: Double): Double = if (accM <= 0.0) HitConst.DEFAULT_ACCURACY_M else accM

/** Geometry of ONE ray against ONE victim circle. */
data class ShotGeometry(
    val hit: Boolean,
    /** shooter -> victim distance in metres */
    val distance: Double,
    /** signed angle (bearing - theta) in degrees */
    val errDeg: Double,
    /** perpendicular distance of the victim from the ray (valid only when [inFront]) */
    val missMeters: Double,
    val radius: Double,
    /** false when |err| >= 90 deg, i.e. the victim is beside/behind the shooter */
    val inFront: Boolean
) {
    /** 0 = dead centre, 1 = exactly on the edge. Lower is better for aim assist. */
    val ratio: Double get() = if (radius <= 0.0) Double.MAX_VALUE else missMeters / radius
}

/**
 * Core hit test. d = haversine(S,V); err = signed(bearing(S,V) - theta);
 * |err| >= 90 -> miss; missMeters = d * sin(|err|); hit if d <= rangeM and missMeters <= radius.
 * [rangeM] must already include the ADS x1.15 bonus.
 */
fun evaluateHit(
    sLat: Double, sLng: Double, thetaDeg: Double,
    vLat: Double, vLng: Double,
    rangeM: Double, radius: Double
): ShotGeometry {
    val d = haversineMeters(sLat, sLng, vLat, vLng)
    val b = bearingDegreesD(sLat, sLng, vLat, vLng)
    val err = signedAngleDeltaD(thetaDeg, b)
    val absErr = abs(err)
    if (absErr >= 90.0) {
        return ShotGeometry(false, d, err, Double.MAX_VALUE, radius, false)
    }
    val miss = d * sin(Math.toRadians(absErr))
    val hit = d <= rangeM && miss <= radius
    return ShotGeometry(hit, d, err, miss, radius, true)
}

/**
 * Where is a victim "now"? Position fresher than 1 s is used as is; between 1 s and 3 s it is
 * extrapolated with speed + bearing; older than 3 s the player is not hittable (null).
 */
fun deadReckon(lat: Double, lng: Double, speedMps: Double, bearingDeg: Double, ageMs: Long): GeoPoint? {
    if (ageMs <= HitConst.FRESH_POSITION_MS) return GeoPoint(lat, lng)
    if (ageMs > HitConst.MAX_EXTRAPOLATE_MS) return null
    val v = speedMps.coerceIn(0.0, HitConst.MAX_SPEED_MPS)
    if (v < 0.05) return GeoPoint(lat, lng)
    return destinationPoint(lat, lng, bearingDeg, v * ageMs / 1000.0)
}

/**
 * Full damage up to 50% of the range, then linear down to 60% of the damage at max range
 * (and beyond). Always at least 1.
 */
fun damageWithFalloff(baseDamage: Int, distanceM: Double, rangeM: Double): Int {
    val startAt = rangeM * HitConst.FALLOFF_START
    val factor = when {
        distanceM <= startAt -> 1.0
        distanceM >= rangeM -> HitConst.FALLOFF_MIN_FACTOR
        else -> {
            val t = (distanceM - startAt) / (rangeM - startAt)
            1.0 - (1.0 - HitConst.FALLOFF_MIN_FACTOR) * t
        }
    }
    return (baseDamage * factor).roundToInt().coerceAtLeast(1)
}
