package com.tacticalbr.game.audio

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.tacticalbr.game.model.WeaponType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Low-latency game audio, haptics and torch muzzle flash.
 *
 * Sounds are loaded from res/raw by name (e.g. res/raw/ak47_shot.wav). Any sound that is
 * missing or not yet decoded falls back to a distinct ToneGenerator beep, so feedback works
 * even before the audio assets are added.
 *
 * Manifest: <uses-permission android:name="android.permission.VIBRATE" />
 */
class SoundAndHapticManager(private val context: Context) {

    private data class ToneSpec(val toneType: Int, val durationMs: Int)

    private data class GunProfile(
        val soundKey: String,
        val vibrationMs: Long,
        val vibrationAmplitude: Int
    )

    private val soundKeys = listOf(
        KEY_AK47, KEY_M4A1, KEY_AWM, KEY_M1887, KEY_MP40,
        KEY_EMPTY, KEY_RELOAD, KEY_HIT, KEY_DAMAGE, KEY_HEARTBEAT,
        KEY_VOICE_KNOCKED, KEY_VOICE_REVIVE, KEY_SONAR,
        KEY_ZONE, KEY_LOOT, KEY_COUNTDOWN
    )

    /** Distinct fallback beep per sound key. */
    private val fallbackTones = mapOf(
        KEY_AK47 to ToneSpec(ToneGenerator.TONE_DTMF_1, 40),
        KEY_M4A1 to ToneSpec(ToneGenerator.TONE_DTMF_2, 40),
        KEY_AWM to ToneSpec(ToneGenerator.TONE_DTMF_0, 120),
        KEY_M1887 to ToneSpec(ToneGenerator.TONE_DTMF_3, 90),
        KEY_MP40 to ToneSpec(ToneGenerator.TONE_DTMF_4, 30),
        KEY_EMPTY to ToneSpec(ToneGenerator.TONE_PROP_NACK, 40),
        KEY_RELOAD to ToneSpec(ToneGenerator.TONE_PROP_PROMPT, 80),
        KEY_HIT to ToneSpec(ToneGenerator.TONE_PROP_ACK, 60),
        KEY_DAMAGE to ToneSpec(ToneGenerator.TONE_SUP_ERROR, 150),
        KEY_HEARTBEAT to ToneSpec(ToneGenerator.TONE_DTMF_5, 60),
        KEY_VOICE_KNOCKED to ToneSpec(ToneGenerator.TONE_PROP_BEEP2, 120),
        KEY_VOICE_REVIVE to ToneSpec(ToneGenerator.TONE_PROP_BEEP, 120),
        KEY_SONAR to ToneSpec(ToneGenerator.TONE_DTMF_A, 50),
        KEY_ZONE to ToneSpec(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 150),
        KEY_LOOT to ToneSpec(ToneGenerator.TONE_PROP_ACK, 100),
        KEY_COUNTDOWN to ToneSpec(ToneGenerator.TONE_DTMF_D, 80)
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var released = false

    /** 0..1, set from Settings. */
    @Volatile var volume: Float = 1f
    /** Settings switch; when false nothing vibrates. */
    @Volatile var hapticsEnabled: Boolean = true

    // ---------------------------------------------------------------------------------------
    // SoundPool
    // ---------------------------------------------------------------------------------------

    private val loadedSampleIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val soundIds = HashMap<String, Int>()

    private val soundPool: SoundPool? = runCatching {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        SoundPool.Builder()
            .setMaxStreams(MAX_STREAMS)
            .setAudioAttributes(attributes)
            .build()
    }.getOrNull()

    private val toneGenerator: ToneGenerator? by lazy {
        runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, TONE_VOLUME) }.getOrNull()
    }

    // ---------------------------------------------------------------------------------------
    // Haptics & torch
    // ---------------------------------------------------------------------------------------

    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    private val cameraManager: CameraManager? =
        runCatching { context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager }.getOrNull()

    private val backCameraId: String? by lazy {
        runCatching {
            cameraManager?.cameraIdList?.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            }
        }.getOrNull()
    }

    private var torchJob: Job? = null
    private var heartbeatJob: Job? = null

    @Volatile
    private var torchOn = false

    init {
        soundPool?.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) loadedSampleIds.add(sampleId)
        }
        soundKeys.forEach { key -> soundIds[key] = loadSound(key) }
    }

    private fun loadSound(name: String): Int = runCatching {
        val resId = context.resources.getIdentifier(name, "raw", context.packageName)
        if (resId == 0) 0 else (soundPool?.load(context, resId, 1) ?: 0)
    }.getOrDefault(0)

    // ---------------------------------------------------------------------------------------
    // Public API
    // ---------------------------------------------------------------------------------------

    fun playGunFire(weapon: WeaponType) {
        if (released) return
        val profile = when (weapon) {
            WeaponType.AK47 -> GunProfile(KEY_AK47, 45L, 220)
            WeaponType.M4A1 -> GunProfile(KEY_M4A1, 45L, 220)
            WeaponType.AWM -> GunProfile(KEY_AWM, 120L, 255)
            WeaponType.M1887 -> GunProfile(KEY_M1887, 90L, 240)
            WeaponType.MP40 -> GunProfile(KEY_MP40, 30L, 180)
            else -> GunProfile(KEY_MP40, 30L, 180)
        }
        playSound(weapon.soundKey)
        vibrateOneShot(profile.vibrationMs, profile.vibrationAmplitude)
        blinkMuzzleFlash(MUZZLE_FLASH_MS)
    }

    fun playEmptyOrJammed() {
        if (released) return
        playSound(KEY_EMPTY)
        vibrateOneShot(20L, 100)
    }

    fun playReload() {
        if (released) return
        playSound(KEY_RELOAD)
        vibrateWaveform(
            timings = longArrayOf(0, 40, 150, 60),
            amplitudes = intArrayOf(0, 180, 0, 255)
        )
    }

    fun playHitMarker() {
        if (released) return
        playSound(KEY_HIT)
        vibrateWaveform(
            timings = longArrayOf(0, 30, 30, 30),
            amplitudes = intArrayOf(0, 220, 0, 220)
        )
    }

    fun playDamageTaken() {
        if (released) return
        playSound(KEY_DAMAGE)
        vibrateOneShot(250L, 255)
    }

    fun setLowHealthHeartbeat(isLowHp: Boolean) {
        if (released) return
        if (!isLowHp) {
            heartbeatJob?.cancel()
            heartbeatJob = null
            return
        }
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (isActive) {
                playSound(KEY_HEARTBEAT)
                vibrateWaveform(
                    timings = longArrayOf(0, 40, 110, 40),
                    amplitudes = intArrayOf(0, 120, 0, 90)
                )
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    fun playSonarBeep() {
        if (released) return
        playSound(KEY_SONAR)
        vibrateOneShot(15L, 80)
    }

    fun playZoneWarning() {
        if (released) return
        playSound(KEY_ZONE)
        vibrateWaveform(longArrayOf(0, 120, 80, 120), intArrayOf(0, 255, 0, 255))
    }

    fun playLootPickup() {
        if (released) return
        playSound(KEY_LOOT)
        vibrateWaveform(longArrayOf(0, 40, 40, 80), intArrayOf(0, 160, 0, 220))
    }

    fun playCountdownBeep() {
        if (released) return
        playSound(KEY_COUNTDOWN)
    }

    /** Short haptic tick when the sights settle (ADS). */
    fun playScopeTick() {
        if (released) return
        vibrateOneShot(12L, 120)
    }

    /** Tiny tick while a loot ring is filling. */
    fun playLootTick() {
        if (released) return
        vibrateOneShot(10L, 90)
    }

    fun playVoiceAlert(isKnock: Boolean) {
        if (released) return
        playSound(if (isKnock) KEY_VOICE_KNOCKED else KEY_VOICE_REVIVE)
    }

    private var knockJob: Job? = null

    /** Continuous "you are down" vibration. */
    fun setKnockedVibration(on: Boolean) {
        if (released) return
        if (!on) {
            knockJob?.cancel(); knockJob = null
            runCatching { vibrator?.cancel() }
            return
        }
        if (knockJob?.isActive == true) return
        knockJob = scope.launch {
            while (isActive) {
                vibrateOneShot(350L, 160)
                delay(700L)
            }
        }
    }

    fun release() {
        if (released) return
        released = true
        knockJob?.cancel()
        heartbeatJob?.cancel()
        heartbeatJob = null
        torchJob?.cancel()
        torchJob = null
        scope.cancel()
        setTorch(false)
        runCatching { vibrator?.cancel() }
        runCatching { soundPool?.release() }
        runCatching { toneGenerator?.release() }
        loadedSampleIds.clear()
    }

    // ---------------------------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------------------------

    private fun playSound(key: String) {
        val sampleId = soundIds[key] ?: 0
        if (sampleId != 0 && loadedSampleIds.contains(sampleId)) {
            val v = volume.coerceIn(0f, 1f)
            if (v <= 0.001f) return
            val streamId = runCatching {
                soundPool?.play(sampleId, v, v, 1, 0, 1f) ?: 0
            }.getOrDefault(0)
            if (streamId != 0) return
        }
        playFallbackTone(key)
    }

    private fun playFallbackTone(key: String) {
        val spec = fallbackTones[key] ?: return
        if (volume <= 0.001f) return
        runCatching { toneGenerator?.startTone(spec.toneType, spec.durationMs) }
    }

    private fun vibrateOneShot(durationMs: Long, amplitude: Int) {
        if (!hapticsEnabled) return
        val v = vibrator ?: return
        runCatching {
            if (!v.hasVibrator()) return
            val effect = if (v.hasAmplitudeControl()) {
                VibrationEffect.createOneShot(durationMs, amplitude.coerceIn(1, 255))
            } else {
                VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
            }
            v.vibrate(effect)
        }
    }

    private fun vibrateWaveform(timings: LongArray, amplitudes: IntArray) {
        if (!hapticsEnabled) return
        val v = vibrator ?: return
        runCatching {
            if (!v.hasVibrator()) return
            val effect = if (v.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(timings, amplitudes, NO_REPEAT)
            } else {
                VibrationEffect.createWaveform(timings, NO_REPEAT)
            }
            v.vibrate(effect)
        }
    }

    private fun blinkMuzzleFlash(durationMs: Long) {
        if (backCameraId == null) return
        if (torchJob?.isActive == true) return // skip overlapping flashes during rapid fire
        torchJob = scope.launch {
            try {
                setTorch(true)
                delay(durationMs)
            } finally {
                setTorch(false)
            }
        }
    }

    private fun setTorch(enabled: Boolean) {
        val id = backCameraId ?: return
        runCatching {
            cameraManager?.setTorchMode(id, enabled)
            torchOn = enabled
        }
    }

    private companion object {
        const val MAX_STREAMS = 8
        const val TONE_VOLUME = 80
        const val MUZZLE_FLASH_MS = 35L
        const val HEARTBEAT_INTERVAL_MS = 1000L
        const val NO_REPEAT = -1

        const val KEY_AK47 = "ak47_shot"
        const val KEY_M4A1 = "m4a1_shot"
        const val KEY_AWM = "awm_shot"
        const val KEY_M1887 = "m1887_shot"
        const val KEY_MP40 = "mp40_shot"
        const val KEY_EMPTY = "empty_click"
        const val KEY_RELOAD = "mag_reload"
        const val KEY_HIT = "hit_confirm_ting"
        const val KEY_DAMAGE = "damage_impact"
        const val KEY_HEARTBEAT = "heartbeat_loop"
        const val KEY_VOICE_KNOCKED = "voice_enemy_knocked"
        const val KEY_VOICE_REVIVE = "voice_teammate_revive"
        const val KEY_SONAR = "sonar_beep"
        const val KEY_ZONE = "zone_warning"
        const val KEY_LOOT = "loot_pickup"
        const val KEY_COUNTDOWN = "countdown_beep"
    }
}



