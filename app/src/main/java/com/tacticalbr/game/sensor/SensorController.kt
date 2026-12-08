package com.tacticalbr.game.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.tacticalbr.game.model.UiGripMode
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Orientation of the "gun barrel" = the direction the BACK of the phone faces (-Z device axis).
 * That is orientation-independent: it works in landscape or portrait, held like a gun.
 *
 *  - azimuth   : compass heading of the barrel, low-pass filtered (rotation vector = sensor fusion)
 *  - elevation : barrel angle above horizon. ~0 = phone upright/forward, -90 = screen facing sky
 *  - gripMode  : GUN_GRIP (upright, dim HUD) / TACTICAL_HUD (tilted toward face), with hysteresis
 *  - flick     : fast DOWNWARD acceleration in the WORLD frame (not a generic shake) + cooldown
 */
class SensorController(context: Context) : SensorEventListener {

    private val sensorManager =
        context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val linearAccelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val gyroSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val isRotationSensorAvailable: Boolean get() = rotationSensor != null

    private val _azimuth = MutableStateFlow(0f)
    val azimuth: StateFlow<Float> = _azimuth.asStateFlow()

    private val _elevation = MutableStateFlow(0f)
    val elevation: StateFlow<Float> = _elevation.asStateFlow()

    private val _isCalibrated = MutableStateFlow(false)
    val isCalibrated: StateFlow<Boolean> = _isCalibrated.asStateFlow()

    private val _gripMode = MutableStateFlow(UiGripMode.TACTICAL_HUD)
    val gripMode: StateFlow<UiGripMode> = _gripMode.asStateFlow()

    private val _adsActive = MutableStateFlow(false)
    /** Scoped: barrel elevation -10..+15 deg and gyro < 0.3 rad/s for 400 ms. */
    val adsActive: StateFlow<Boolean> = _adsActive.asStateFlow()

    private val _moving = MutableStateFlow(false)
    /** Walking / running, detected from the accelerometer (no permission needed). */
    val moving: StateFlow<Boolean> = _moving.asStateFlow()

    private val _onReloadFlick = MutableSharedFlow<Unit>(
        replay = 0, extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val onReloadFlick: SharedFlow<Unit> = _onReloadFlick.asSharedFlow()

    /** true = phone held like a TV remote (top edge is the barrel); false = camera side is the barrel. */
    @Volatile var remoteHold: Boolean = true

    private var isListening = false
    private val rotationMatrix = FloatArray(9)
    private val remapped = FloatArray(9)
    private val orientation = FloatArray(3)
    private val rotValues = FloatArray(4)
    private var haveMatrix = false

    private var seeded = false
    private var fSin = 0f
    private var fCos = 1f

    private var pendingGrip: UiGripMode? = null
    private var pendingSinceMs = 0L
    private var lastFlickMs = Long.MIN_VALUE / 2

    private var stillSinceMs = 0L
    private var lastElevation = 0f
    private var accEnergy = 0f
    private var movingClearAtMs = 0L

    fun startListening() {
        if (isListening) return
        isListening = true
        seeded = false
        haveMatrix = false
        pendingGrip = null
        rotationSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        linearAccelSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        gyroSensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stopListening() {
        if (!isListening) return
        isListening = false
        sensorManager.unregisterListener(this)
        _adsActive.value = false
        _moving.value = false
        stillSinceMs = 0L
    }

    /** "Skip" on the calibration card (some phones never report accuracy changes). */
    fun markCalibrated() { _isCalibrated.value = true }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type != Sensor.TYPE_ROTATION_VECTOR) return
        _isCalibrated.value = accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> onRotation(event)
            Sensor.TYPE_LINEAR_ACCELERATION -> onLinearAccel(event)
            Sensor.TYPE_GYROSCOPE -> onGyro(event)
        }
    }

    private fun onRotation(event: SensorEvent) {
        val v = if (event.values.size > 4) {
            System.arraycopy(event.values, 0, rotValues, 0, 4); rotValues
        } else event.values
        SensorManager.getRotationMatrixFromVector(rotationMatrix, v)
        haveMatrix = true

        val az: Float
        val elev: Float
        // Held fully upright (top edge pointing at the sky) the top edge has no horizontal direction:
        // fall back to the back-camera axis so the compass does not spin.
        val topNearVertical = kotlin.math.abs(rotationMatrix[7]) > 0.9f
        if (remoteHold && !topNearVertical) {
            // REMOTE hold (like a TV remote): the barrel is the TOP EDGE of the phone = device +Y axis.
            // Column 1 of the device->world rotation matrix is the world vector of +Y (east, north, up).
            az = atan2(rotationMatrix[1], rotationMatrix[4])
            elev = Math.toDegrees(asin(rotationMatrix[7].coerceIn(-1f, 1f).toDouble())).toFloat()
        } else {
            // CAMERA hold: the barrel is the back camera axis (-Z).
            SensorManager.remapCoordinateSystem(
                rotationMatrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped
            )
            SensorManager.getOrientation(remapped, orientation)
            az = orientation[0]
            elev = Math.toDegrees(asin((-rotationMatrix[8]).coerceIn(-1f, 1f).toDouble())).toFloat()
        }
        _elevation.value = elev
        lastElevation = elev

        val sn = sin(az)
        val cs = cos(az)
        if (!seeded) { fSin = sn; fCos = cs; seeded = true }
        else { fSin += AZ_ALPHA * (sn - fSin); fCos += AZ_ALPHA * (cs - fCos) }
        var deg = Math.toDegrees(atan2(fSin, fCos).toDouble()).toFloat()
        deg = ((deg % 360f) + 360f) % 360f
        _azimuth.value = deg

        updateGrip(elev, event.timestamp / 1_000_000L)
    }

    /** Hysteresis band: GUN above -25, HUD below -45, in between keep the current mode. */
    private fun updateGrip(elev: Float, nowMs: Long) {
        val candidate = when {
            elev > GUN_ABOVE -> UiGripMode.GUN_GRIP
            elev < HUD_BELOW -> UiGripMode.TACTICAL_HUD
            else -> null
        }
        if (candidate == null || candidate == _gripMode.value) { pendingGrip = null; return }
        if (pendingGrip != candidate) { pendingGrip = candidate; pendingSinceMs = nowMs; return }
        if (nowMs - pendingSinceMs >= GRIP_DEBOUNCE_MS) { _gripMode.value = candidate; pendingGrip = null }
    }

    /** Gyro quiet for 400 ms while the barrel is roughly level = looking down the sights. */
    private fun onGyro(event: SensorEvent) {
        val gx = event.values[0]; val gy = event.values[1]; val gz = event.values[2]
        val mag = sqrt(gx * gx + gy * gy + gz * gz)
        val nowMs = event.timestamp / 1_000_000L
        if (mag < ADS_GYRO_MAX) {
            if (stillSinceMs == 0L) stillSinceMs = nowMs
        } else stillSinceMs = 0L
        val levelOk = lastElevation >= ADS_ELEV_MIN && lastElevation <= ADS_ELEV_MAX
        val ads = levelOk && stillSinceMs != 0L && nowMs - stillSinceMs >= ADS_HOLD_MS
        if (ads != _adsActive.value) _adsActive.value = ads
    }

    private fun onLinearAccel(event: SensorEvent) {
        if (!haveMatrix) return
        val ax = event.values[0]; val ay = event.values[1]; val az = event.values[2]
        // Gait detector: smoothed energy of the linear acceleration (walking ~ 1-3 m/s^2 rms).
        val e = minOf(ax * ax + ay * ay + az * az, MOTION_CLAMP)   // clamp: a single reload flick must not read as walking
        accEnergy += MOTION_ALPHA * (e - accEnergy)
        val nowT = event.timestamp / 1_000_000L
        if (accEnergy > MOTION_ON * MOTION_ON) {
            movingClearAtMs = nowT + MOTION_HOLD_MS
            if (!_moving.value) _moving.value = true
        } else if (_moving.value && nowT > movingClearAtMs && accEnergy < MOTION_OFF * MOTION_OFF) {
            _moving.value = false
        }
        // World-frame vertical acceleration (up is +).
        val worldUp = rotationMatrix[6] * ax + rotationMatrix[7] * ay + rotationMatrix[8] * az
        if (worldUp > FLICK_DOWN_THRESHOLD) return          // only a sharp DOWNWARD flick counts
        val nowMs = event.timestamp / 1_000_000L
        if (nowMs - lastFlickMs < FLICK_COOLDOWN_MS) return
        lastFlickMs = nowMs
        _onReloadFlick.tryEmit(Unit)
    }

    private companion object {
        const val AZ_ALPHA = 0.15f
        const val GUN_ABOVE = -25f
        const val HUD_BELOW = -45f
        const val GRIP_DEBOUNCE_MS = 200L
        const val FLICK_DOWN_THRESHOLD = -13f   // m/s^2, downward
        const val FLICK_COOLDOWN_MS = 1500L
        const val ADS_GYRO_MAX = 0.3f           // rad/s
        const val ADS_HOLD_MS = 400L
        const val ADS_ELEV_MIN = -10f
        const val ADS_ELEV_MAX = 15f
        const val MOTION_ALPHA = 0.03f
        const val MOTION_CLAMP = 9f
        const val MOTION_ON = 1.2f              // m/s^2 rms
        const val MOTION_OFF = 0.5f
        const val MOTION_HOLD_MS = 1500L
    }
}
