package com.tacticalbr.game.model

import kotlinx.serialization.Serializable

@Serializable
enum class Team { RED, BLUE }

@Serializable
enum class PlayerState { ALIVE, KNOCKED, DEAD }

enum class UiGripMode { GUN_GRIP, TACTICAL_HUD }

/** The four app screens. */
enum class Screen { HOME, LOBBY, MATCH, RESULT }

@Serializable
enum class FireMode { AUTO, SINGLE, BURST }

/**
 * Weapons are DATA. A new gun = one new enum entry (+ optional sound file named [soundKey] in res/raw).
 *
 * @property rWeapon base hit-circle radius in metres (before stance / GPS-accuracy / difficulty scaling)
 * @property bulletSpeed virtual bullet speed in m/s (impact delay = distance / speed)
 * @property recoilKickDeg every shot widens the spread by a random 0.5..recoilKickDeg
 * @property maxSpreadDeg spread cap
 * @property spreadDecayDegPerSec how fast the spread shrinks when not firing
 */
@Serializable
enum class WeaponType(
    val displayName: String,
    val fireMode: FireMode,
    val damage: Int,
    val magSize: Int,
    val spareMags: Int,
    val fireRateMs: Long,
    val reloadTimeMs: Long,
    val rangeM: Double,
    val rWeapon: Double,
    val bulletSpeed: Double,
    val recoilKickDeg: Float,
    val maxSpreadDeg: Float,
    val spreadDecayDegPerSec: Float,
    val soundKey: String,
    val burstCount: Int
) {
    AK47("AK-47", FireMode.AUTO, 25, 30, 3, 120L, 2000L, 50.0, 5.0, 80.0, 1.4f, 6.0f, 9.0f, "ak47_shot", 1),
    AWM("AWM", FireMode.SINGLE, 90, 5, 3, 1500L, 3000L, 100.0, 3.5, 150.0, 1.0f, 1.5f, 3.0f, "awm_shot", 1),
    M4A1("M4A1", FireMode.AUTO, 20, 35, 3, 100L, 1800L, 60.0, 5.0, 85.0, 1.0f, 4.5f, 10.0f, "m4a1_shot", 1),
    MP40("MP40 SMG", FireMode.AUTO, 15, 40, 3, 75L, 1500L, 25.0, 6.0, 70.0, 1.6f, 7.0f, 8.0f, "mp40_shot", 1),
    M1887("M1887 Shotgun", FireMode.SINGLE, 100, 2, 3, 800L, 2200L, 15.0, 8.0, 50.0, 2.0f, 3.0f, 4.0f, "m1887_shot", 1);

    val id: String get() = name
    val isAuto: Boolean get() = fireMode == FireMode.AUTO

    /** 0..1 bars for the lobby comparison panel. */
    val damageBar: Float get() = (damage / 100f).coerceIn(0f, 1f)
    val rangeBar: Float get() = (rangeM / 100.0).toFloat().coerceIn(0f, 1f)
    val spareMag: Int get() = magSize * spareMags
}

@Serializable
enum class AbilityType(
    val displayName: String,
    val description: String,
    val durationMs: Long,
    val cooldownMs: Long
) {
    MEDIC_AURA("Medic Aura", "Heal 50 HP / 5s (3m)", 5000L, 25000L),
    KINETIC_VEST("Kinetic Shield", "-50% damage for 6s", 6000L, 25000L),
    EMP_JAMMER("EMP Jammer", "Jam enemies within 15m", 4000L, 25000L),
    HUNTER_PULSE("Radar Pulse", "Beeps faster when aimed at enemy", 8000L, 25000L)
}

@Serializable
enum class GameMode(val displayName: String, val blurb: String) {
    ELIMINATION("Elimination", "Dusri team ke sab players knock karo"),
    DEATHMATCH("Deathmatch", "Team ke 20 kills, 5s me respawn"),
    BATTLE_ROYALE("Battle Royale", "Shrinking zone, last squad alive"),
    TRAINING("Training", "Single phone, virtual dummy 15m aage")
}

/** Host lobby preset: scales the weapon hit-circle radius. */
@Serializable
enum class Difficulty(val displayName: String, val rScale: Double) {
    EASY("Easy", 1.6),
    NORMAL("Normal", 1.0),
    HARD("Hard", 0.6)
}

@Serializable
enum class LootType(val displayName: String, val glyph: String) {
    MEDKIT("Medkit +40 HP", "+"),
    ARMOR("Armor +25", "A"),
    AMMO("Ammo +1 mag", "B"),
    WEAPON_CRATE("Weapon crate", "W")
}

@Serializable
data class LootItem(
    val id: Int,
    val kind: LootType,
    val lat: Double,
    val lng: Double
)

/** Everything the host picks in the lobby. Travels inside every GameStateSync. */
@Serializable
data class ModeConfig(
    val mode: GameMode = GameMode.ELIMINATION,
    val difficulty: Difficulty = Difficulty.NORMAL,
    /** Initial BR zone radius, also the loot spread radius in other modes (50..300). */
    val zoneRadiusM: Int = 120,
    val lootEnabled: Boolean = false,
    /** Battle Royale: every player is their own squad. */
    val brSolo: Boolean = false,
    val scoreLimit: Int = 20,
    /** 0/0 = use the host position at match start. */
    val zoneCentreLat: Double = 0.0,
    val zoneCentreLng: Double = 0.0,
    /** Training dummy strafes slowly instead of standing still. */
    val dummyWalks: Boolean = false,
    /** Elimination / Deathmatch format: 1 = 1v1 duel, 2 = 2v2, 0 = custom (any team sizes). */
    val teamSize: Int = 0
)
