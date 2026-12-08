package com.tacticalbr.game.core

import com.tacticalbr.game.location.GeoPoint
import com.tacticalbr.game.location.haversineMeters
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Simple 1-D Kalman style GPS smoother. Fixes with a large reported accuracy get a small weight,
 * accurate fixes a large one; the uncertainty grows with time and with [processNoiseMps].
 * A jump of more than [resetJumpM] with a GOOD fix resets the filter (teleport / long gap).
 */
class GpsFilter(
    private val processNoiseMps: Double = 3.0,
    private val resetJumpM: Double = 60.0
) {
    var lat = 0.0; private set
    var lng = 0.0; private set
    var hasFix = false; private set
    private var varianceM2 = -1.0
    private var lastMs = 0L

    /** Estimated 1-sigma error in metres (0 before the first fix). */
    val sigmaM: Double get() = if (varianceM2 < 0.0) 0.0 else sqrt(varianceM2)

    fun reset() { hasFix = false; varianceM2 = -1.0; lastMs = 0L }

    fun update(mLat: Double, mLng: Double, accuracyM: Double, tMs: Long): GeoPoint {
        val acc = max(accuracyM, 1.0)
        if (!hasFix || varianceM2 < 0.0) {
            lat = mLat; lng = mLng; varianceM2 = acc * acc; hasFix = true; lastMs = tMs
            return GeoPoint(lat, lng)
        }
        val dt = max(0L, tMs - lastMs) / 1000.0
        lastMs = tMs
        varianceM2 += dt * processNoiseMps * processNoiseMps
        if (haversineMeters(lat, lng, mLat, mLng) > resetJumpM && acc < 15.0) {
            lat = mLat; lng = mLng; varianceM2 = acc * acc
            return GeoPoint(lat, lng)
        }
        val k = varianceM2 / (varianceM2 + acc * acc)
        lat += k * (mLat - lat)
        lng += k * (mLng - lng)
        varianceM2 = (1.0 - k) * varianceM2
        return GeoPoint(lat, lng)
    }
}
