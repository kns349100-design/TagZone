package com.tacticalbr.game.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.tacticalbr.game.core.GpsFilter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Wraps the fused location provider: 500 ms updates while moving / playing, 1 s when the player
 * has been standing still ([setStill]). Every fix goes through a [GpsFilter] (accuracy-weighted
 * smoothing) and mock providers are detected.
 *
 * Location permission must be granted before [startTracking] is called.
 */
class LocationTracker(context: Context) {

    private val appContext: Context = context.applicationContext
    private val client = LocationServices.getFusedLocationProviderClient(appContext)
    private val filter = GpsFilter()

    private fun buildRequest(still: Boolean): LocationRequest {
        val interval = if (still) STILL_INTERVAL_MS else MOVING_INTERVAL_MS
        return LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, interval)
            .setMinUpdateIntervalMillis(if (still) STILL_INTERVAL_MS / 2 else MIN_UPDATE_INTERVAL_MS)
            .build()
    }

    private val _currentLatLng = MutableStateFlow(0.0 to 0.0)
    /** Latest SMOOTHED (latitude, longitude). Stays (0.0, 0.0) until the first fix; see [hasFix]. */
    val currentLatLng: StateFlow<Pair<Double, Double>> = _currentLatLng.asStateFlow()

    private val _hasFix = MutableStateFlow(false)
    val hasFix: StateFlow<Boolean> = _hasFix.asStateFlow()

    private val _accuracyM = MutableStateFlow(0f)
    /** Estimated horizontal accuracy (metres) after smoothing; 0 = unknown. */
    val accuracyM: StateFlow<Float> = _accuracyM.asStateFlow()

    private val _speedMps = MutableStateFlow(0f)
    val speedMps: StateFlow<Float> = _speedMps.asStateFlow()

    private val _bearingDeg = MutableStateFlow(0f)
    val bearingDeg: StateFlow<Float> = _bearingDeg.asStateFlow()

    private val _isMock = MutableStateFlow(false)
    /** True when the last fix came from a mock (fake GPS) provider. */
    val isMock: StateFlow<Boolean> = _isMock.asStateFlow()

    private var isTracking = false
    private var still = false

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { onFix(it) }
        }
    }

    private fun mockOf(loc: Location): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) loc.isMock
        else @Suppress("DEPRECATION") loc.isFromMockProvider

    private fun onFix(loc: Location) {
        val mock = mockOf(loc)
        _isMock.value = mock
        val acc = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 10.0
        val t = loc.elapsedRealtimeNanos / 1_000_000L
        val p = filter.update(loc.latitude, loc.longitude, acc, t)
        _currentLatLng.value = p.lat to p.lng
        _accuracyM.value = filter.sigmaM.coerceAtLeast(1.0).toFloat()
        _speedMps.value = if (loc.hasSpeed()) loc.speed else 0f
        if (loc.hasBearing() && loc.speed > 0.5f) _bearingDeg.value = loc.bearing
        _hasFix.value = true
    }

    fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** Starts receiving updates. Returns false if permission is missing. */
    fun startTracking(): Boolean {
        if (isTracking) return true
        if (!hasLocationPermission()) return false
        return try {
            client.requestLocationUpdates(buildRequest(still), callback, Looper.getMainLooper())
            isTracking = true
            client.lastLocation.addOnSuccessListener { location ->
                if (location != null && !_hasFix.value) onFix(location)
            }
            true
        } catch (e: SecurityException) {
            false
        }
    }

    /** Battery saver: 1 s updates while the player stands still, back to 500 ms when moving / firing. */
    fun setStill(value: Boolean) {
        if (value == still) return
        still = value
        if (!isTracking) return
        try {
            client.removeLocationUpdates(callback)
            client.requestLocationUpdates(buildRequest(still), callback, Looper.getMainLooper())
        } catch (_: SecurityException) {
            isTracking = false
        }
    }

    fun stopTracking() {
        if (!isTracking) return
        isTracking = false
        client.removeLocationUpdates(callback)
    }

    private companion object {
        const val MOVING_INTERVAL_MS = 500L
        const val MIN_UPDATE_INTERVAL_MS = 300L
        const val STILL_INTERVAL_MS = 1000L
    }
}
