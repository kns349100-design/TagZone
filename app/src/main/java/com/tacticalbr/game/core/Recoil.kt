package com.tacticalbr.game.core

import com.tacticalbr.game.model.WeaponType
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Recoil / spread. Every shot widens the spread by a random 0.5..recoilKickDeg (capped at
 * maxSpreadDeg); it shrinks over time. The azimuth offset of a shot is a random value inside
 * +-spread. The host runs one model per player (authoritative); the client runs another copy
 * for crosshair + haptics only.
 */
class RecoilModel(private val random: Random = Random.Default) {

    var spreadDeg: Float = 0f
        private set
    private var lastMs = 0L

    /** Spread at [nowMs] without firing (decayed). */
    fun spreadAt(nowMs: Long, w: WeaponType): Float {
        decay(nowMs, w)
        return spreadDeg
    }

    /** Register one shot and return the azimuth offset (degrees) to add to the aim. */
    fun onShot(nowMs: Long, w: WeaponType): Float {
        decay(nowMs, w)
        val lo = 0.5f
        val hi = max(lo, w.recoilKickDeg)
        val kick = if (hi <= lo) lo else lo + random.nextFloat() * (hi - lo)
        spreadDeg = min(w.maxSpreadDeg, spreadDeg + kick)
        return (random.nextFloat() * 2f - 1f) * spreadDeg
    }

    fun reset() { spreadDeg = 0f; lastMs = 0L }

    private fun decay(nowMs: Long, w: WeaponType) {
        if (lastMs != 0L && nowMs > lastMs) {
            val dt = (nowMs - lastMs) / 1000f
            spreadDeg = max(0f, spreadDeg - w.spreadDecayDegPerSec * dt)
        }
        if (spreadDeg > w.maxSpreadDeg) spreadDeg = w.maxSpreadDeg
        lastMs = nowMs
    }
}
