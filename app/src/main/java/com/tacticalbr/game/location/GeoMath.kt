package com.tacticalbr.game.location

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

const val EARTH_RADIUS_METERS = 6371000.0

/** Plain lat/lng pair (degrees). */
data class GeoPoint(val lat: Double, val lng: Double)

/** Great-circle distance in metres (haversine). */
fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
    val phi1 = Math.toRadians(lat1)
    val phi2 = Math.toRadians(lat2)
    val deltaPhi = Math.toRadians(lat2 - lat1)
    val deltaLambda = Math.toRadians(lng2 - lng1)
    val sinHalfPhi = sin(deltaPhi / 2.0)
    val sinHalfLambda = sin(deltaLambda / 2.0)
    val a = sinHalfPhi * sinHalfPhi + cos(phi1) * cos(phi2) * sinHalfLambda * sinHalfLambda
    val c = 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
    return EARTH_RADIUS_METERS * c
}

/** Initial bearing from point 1 to point 2 in DOUBLE precision, [0, 360). 0 = north, 90 = east. */
fun bearingDegreesD(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
    val phi1 = Math.toRadians(lat1)
    val phi2 = Math.toRadians(lat2)
    val deltaLambda = Math.toRadians(lng2 - lng1)
    val y = sin(deltaLambda) * cos(phi2)
    val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(deltaLambda)
    val degrees = Math.toDegrees(atan2(y, x))
    val normalized = ((degrees % 360.0) + 360.0) % 360.0
    return if (normalized >= 360.0) 0.0 else normalized
}

/** Float version for UI code (0f..360f). */
fun bearingDegrees(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Float {
    val result = bearingDegreesD(lat1, lng1, lat2, lng2).toFloat()
    return if (result >= 360f) 0f else result
}

/** Shortest angular error 0f..180f. */
fun angularDifference(gunAzimuth: Float, targetBearing: Float): Float =
    abs((gunAzimuth - targetBearing + 540f) % 360f - 180f)

/** Signed shortest difference (target - from) in -180..180. */
fun signedAngleDelta(from: Float, target: Float): Float =
    ((target - from + 540f) % 360f) - 180f

/** Signed shortest difference (target - from) in (-180, 180], double precision. */
fun signedAngleDeltaD(from: Double, target: Double): Double {
    var d = (target - from) % 360.0
    if (d > 180.0) d -= 360.0
    if (d <= -180.0) d += 360.0
    return d
}

/** Point reached from (lat,lng) travelling [distanceM] along [bearingDeg] on the sphere. */
fun destinationPoint(lat: Double, lng: Double, bearingDeg: Double, distanceM: Double): GeoPoint {
    val delta = distanceM / EARTH_RADIUS_METERS
    val theta = Math.toRadians(bearingDeg)
    val phi1 = Math.toRadians(lat)
    val lambda1 = Math.toRadians(lng)
    val sinPhi2 = sin(phi1) * cos(delta) + cos(phi1) * sin(delta) * cos(theta)
    val phi2 = asin(sinPhi2.coerceIn(-1.0, 1.0))
    val lambda2 = lambda1 + atan2(
        sin(theta) * sin(delta) * cos(phi1),
        cos(delta) - sin(phi1) * sinPhi2
    )
    var lng2 = Math.toDegrees(lambda2)
    lng2 = ((lng2 + 540.0) % 360.0) - 180.0
    return GeoPoint(Math.toDegrees(phi2), lng2)
}
