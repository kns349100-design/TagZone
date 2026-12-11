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
        AK47("AK-47", FireMode.AUTO, 25, 30, 3, 120L, 2000L, 50.0, 5.0, 80.0, 1.4f, 6.0f, 9.0f, "gun_ak47_shot", 1),
    AWM("AWM / AWP", FireMode.SINGLE, 90, 5, 3, 1500L, 3000L, 100.0, 3.5, 150.0, 1.0f, 1.5f, 3.0f, "gun_awp_shot", 1),
    M4A1("M4A4 / M4A1", FireMode.AUTO, 20, 35, 3, 100L, 1800L, 60.0, 5.0, 85.0, 1.0f, 4.5f, 10.0f, "gun_m4a4_shot", 1),
    MP40("MP40 / MP5", FireMode.AUTO, 15, 40, 3, 75L, 1500L, 25.0, 6.0, 70.0, 1.6f, 7.0f, 8.0f, "gun_mp5_shot", 1),
    M1887("XM1014 / M1887", FireMode.SINGLE, 100, 2, 3, 800L, 2200L, 15.0, 8.0, 50.0, 2.0f, 3.0f, 4.0f, "gun_xm1014_shot", 1),
    HK416("M416 (HK416)", FireMode.AUTO, 25, 30, 3, 90L, 1850L, 75.0, 4.8, 92.0, 0.95f, 4.2f, 10.5f, "gun_hk416_shot", 1),
    AUG("AUG A3", FireMode.AUTO, 26, 30, 3, 92L, 2000L, 80.0, 4.5, 95.0, 0.9f, 4.0f, 10.0f, "gun_aug_shot", 1),
    F2000("F2000", FireMode.AUTO, 23, 30, 3, 80L, 1950L, 68.0, 5.0, 88.0, 1.0f, 4.8f, 9.5f, "gun_f2000_shot", 1),
    M762("Beryl M762", FireMode.AUTO, 30, 30, 3, 95L, 2200L, 62.0, 5.2, 84.0, 1.7f, 6.8f, 8.5f, "gun_m762_shot", 1),
    SCAR20("SCAR-20 DMR", FireMode.SINGLE, 55, 20, 3, 260L, 2300L, 105.0, 4.0, 130.0, 1.3f, 2.5f, 6.0f, "gun_scar20_shot", 1),
    KAR98K("Kar98k", FireMode.SINGLE, 82, 5, 3, 1200L, 2700L, 110.0, 3.8, 145.0, 1.1f, 1.8f, 3.5f, "gun_kar98k_shot", 1),
    SVD("Dragunov SVD", FireMode.SINGLE, 60, 10, 3, 300L, 2250L, 105.0, 4.0, 135.0, 1.4f, 2.6f, 5.5f, "gun_svd_shot", 1),
    MP7("MP7 SMG", FireMode.AUTO, 17, 40, 3, 68L, 1600L, 32.0, 6.2, 70.0, 1.3f, 6.2f, 9.0f, "gun_mp7_shot", 1),
    P90("P90", FireMode.AUTO, 17, 50, 2, 65L, 2000L, 36.0, 6.0, 74.0, 1.2f, 5.8f, 9.5f, "gun_p90_shot", 1),
    UMP45("UMP45", FireMode.AUTO, 22, 25, 3, 95L, 1700L, 42.0, 5.8, 76.0, 1.3f, 5.2f, 9.0f, "gun_ump45_shot", 1),
    NEGEV("Negev LMG", FireMode.AUTO, 24, 100, 2, 75L, 3400L, 65.0, 5.5, 86.0, 1.5f, 7.2f, 8.0f, "gun_negev_shot", 1),
    DEAGLE("Desert Eagle", FireMode.SINGLE, 45, 7, 4, 280L, 1600L, 45.0, 5.0, 95.0, 1.8f, 3.5f, 7.0f, "gun_deagle_shot", 1),
    GLOCK17("Glock 17", FireMode.AUTO, 16, 17, 4, 130L, 1350L, 30.0, 6.0, 70.0, 1.1f, 5.0f, 10.0f, "gun_glock17_shot", 1),
    PYTHON("Colt Python", FireMode.SINGLE, 50, 6, 4, 340L, 1850L, 48.0, 4.8, 98.0, 1.9f, 3.2f, 6.5f, "gun_python_shot", 1),
    USP("USP Tactical", FireMode.SINGLE, 22, 12, 4, 160L, 1400L, 38.0, 5.5, 78.0, 1.0f, 4.0f, 10.0f, "gun_usp_shot", 1);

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


