package com.tacticalbr.game.location

import com.tacticalbr.game.core.HitConst
import com.tacticalbr.game.core.evaluateHit
import com.tacticalbr.game.core.hitRadius
import com.tacticalbr.game.core.stanceOf
import com.tacticalbr.game.model.WeaponType
import kotlin.math.abs
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** A shot as the server sees it: who, with what, from where, aimed where (recoil already applied). */
data class ShotContext(
    val shooterId: String,
    val weapon: WeaponType,
    val lat: Double,
    val lng: Double,
    /** Final aim azimuth theta in degrees (aim + recoil/spread). */
    val thetaDeg: Double,
    val ads: Boolean = false,
    val moving: Boolean = false,
    /** Resolved shooter GPS accuracy in metres (already defaulted when unknown). */
    val shooterAccuracyM: Double = HitConst.DEFAULT_ACCURACY_M,
    /** Host lobby preset scale for R_weapon (Easy 1.6 / Normal 1.0 / Hard 0.6). */
    val difficultyScale: Double = 1.0
)

/** A potential target and its (dead-reckoned) position. */
data class TargetContext(
    val playerId: String,
    val lat: Double,
    val lng: Double,
    /** Resolved victim GPS accuracy in metres (0 for a virtual dummy). */
    val accuracyM: Double = HitConst.DEFAULT_ACCURACY_M
)

/** Geometric outcome of one shot against one target. */
data class AimResult(
    val isHit: Boolean,
    val distanceMeters: Double,
    val angleErrorDegrees: Float,
    val missMeters: Double = 0.0,
    val radius: Double = 0.0,
    val inFront: Boolean = true
) {
    /** 0 = centre, 1 = edge of the hit circle. */
    val ratio: Double get() = if (radius <= 0.0) Double.MAX_VALUE else missMeters / radius
}

/**
 * A hit reported directly by hardware (for example an IR receiver on the victim),
 * independent of GPS geometry.
 */
data class ExternalHit(
    val shooterId: String,
    val weaponId: String,
    /** [weaponId] resolved to a [WeaponType], or null if it is not a known weapon. */
    val weapon: WeaponType?,
    val receivedAtMs: Long
)

/**
 * Source of hit detection. Two models are supported behind one interface:
 *  - Geometric: the host calls [evaluateShot] using GPS positions and the gun azimuth.
 *  - External: the provider emits [externalHits] (a future hardware add-on reports hits itself).
 */
interface AimingProvider {

    /** Human readable provider name for logs and UI. */
    val name: String

    /** Hits reported by external hardware. Providers that only use geometry never emit here. */
    val externalHits: SharedFlow<ExternalHit>

    /** Begin listening to the underlying source. Safe to call repeatedly. */
    fun start()

    /** Stop listening and release resources. Safe to call repeatedly. */
    fun stop()

    /**
     * Geometric evaluation of [shot] against [target], or null if this provider does not
     * resolve hits geometrically.
     */
    fun evaluateShot(shot: ShotContext, target: TargetContext): AimResult?
}

/**
 * Default provider = the HIT CIRCLE model:
 * R = clamp(R_weapon * difficulty * stance + 0.25 * (accShooter + accVictim), 2 m, 12 m);
 * hit if the victim is in front, within range (x1.15 when ADS) and its perpendicular distance from
 * the aim ray is <= R.
 */
class SoftwareSensorAimingProvider : AimingProvider {

    override val name: String = "Hit Circle (software sensors)"

    override val externalHits: SharedFlow<ExternalHit> =
        MutableSharedFlow<ExternalHit>(extraBufferCapacity = 1).asSharedFlow()

    override fun start() = Unit

    override fun stop() = Unit

    override fun evaluateShot(shot: ShotContext, target: TargetContext): AimResult {
        val stance = stanceOf(shot.moving, shot.ads)
        val radius = hitRadius(
            shot.weapon.rWeapon, shot.difficultyScale, stance, shot.shooterAccuracyM, target.accuracyM
        )
        val range = shot.weapon.rangeM * (if (shot.ads) HitConst.ADS_RANGE_FACTOR else 1.0)
        val g = evaluateHit(shot.lat, shot.lng, shot.thetaDeg, target.lat, target.lng, range, radius)
        return AimResult(
            isHit = g.hit,
            distanceMeters = g.distance,
            angleErrorDegrees = abs(g.errDeg).toFloat(),
            missMeters = g.missMeters,
            radius = g.radius,
            inFront = g.inFront
        )
    }
}

/**
 * Provider for the ESP32-C3 Type-C IR clip. The clip sends newline-terminated serial
 * lines in the form `HIT_BY:SHOOTER_ID:WEAPON_ID` whenever its IR receiver is hit.
 *
 * The USB serial transport feeds raw text into [feedSerialData] (arbitrary chunking is
 * fine); parsed hits are emitted on [externalHits]. Malformed lines are ignored.
 */
class UsbIrLaserAimingProvider : AimingProvider {

    override val name: String = "USB IR Laser Aiming"

    private val _externalHits = MutableSharedFlow<ExternalHit>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val externalHits: SharedFlow<ExternalHit> = _externalHits.asSharedFlow()

    private val lock = Any()
    private val buffer = StringBuilder()
    private var isRunning = false

    override fun start() {
        synchronized(lock) {
            buffer.setLength(0)
            isRunning = true
        }
    }

    override fun stop() {
        synchronized(lock) {
            isRunning = false
            buffer.setLength(0)
        }
    }

    /** Hardware providers cannot resolve hits geometrically; hits arrive via [externalHits]. */
    override fun evaluateShot(shot: ShotContext, target: TargetContext): AimResult? = null

    /**
     * Accepts a raw chunk from the serial port, splits it into lines and emits every
     * valid hit. Returns the number of hits emitted.
     */
    fun feedSerialData(chunk: String, nowMs: Long = System.currentTimeMillis()): Int {
        val lines = ArrayList<String>()
        synchronized(lock) {
            if (!isRunning) return 0

            buffer.append(chunk)

            var newlineIndex = buffer.indexOf("\n")
            while (newlineIndex >= 0) {
                lines.add(buffer.substring(0, newlineIndex))
                buffer.delete(0, newlineIndex + 1)
                newlineIndex = buffer.indexOf("\n")
            }

            // Guard against a stream that never sends a newline.
            if (buffer.length > MAX_BUFFER_CHARS) buffer.setLength(0)
        }

        var emitted = 0
        for (line in lines) {
            val hit = parseLine(line, nowMs) ?: continue
            if (_externalHits.tryEmit(hit)) emitted++
        }
        return emitted
    }

    /**
     * Parses a single `HIT_BY:SHOOTER_ID:WEAPON_ID` line. Returns null if the line is
     * malformed.
     */
    fun parseLine(line: String, nowMs: Long = System.currentTimeMillis()): ExternalHit? {
        val parts = line.trim().split(':')
        if (parts.size != 3) return null
        if (parts[0] != HIT_PREFIX) return null

        val shooterId = parts[1].trim()
        val weaponId = parts[2].trim()
        if (shooterId.isEmpty() || weaponId.isEmpty()) return null

        val weapon = WeaponType.values().firstOrNull { it.name.equals(weaponId, ignoreCase = true) }
        return ExternalHit(
            shooterId = shooterId,
            weaponId = weaponId,
            weapon = weapon,
            receivedAtMs = nowMs
        )
    }

    private companion object {
        const val HIT_PREFIX = "HIT_BY"
        const val MAX_BUFFER_CHARS = 512
    }
}
