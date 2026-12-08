package com.tacticalbr.game.model

import kotlinx.serialization.Serializable

@Serializable
data class Player(
    val id: String,
    val name: String,
    val team: Team = Team.RED,
    val weapon: WeaponType = WeaponType.AK47,
    val ability: AbilityType = AbilityType.MEDIC_AURA,
    val ready: Boolean = false,
    val isHost: Boolean = false,
    val health: Int = 100,
    val armor: Int = 50,
    val state: PlayerState = PlayerState.ALIVE,
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val hasFix: Boolean = false,
    val azimuth: Float = 0f,
    val pitch: Float = 0f,
    val kills: Int = 0,
    val deaths: Int = 0,
    val knockedTimeRemainingSec: Int = 0,
    val reviveProgress: Float = 0f,
    val isShieldActive: Boolean = false,
    val isJammed: Boolean = false,
    val isPinged: Boolean = false,
    val connected: Boolean = true,
    /** Horizontal GPS accuracy in metres as last reported (0 = unknown). */
    val accuracyM: Float = 0f,
    /** The phone reported a mock (fake) location provider. */
    val isMock: Boolean = false,
    val damageDealt: Int = 0,
    /** Battle Royale placement of this player's squad (0 = not placed yet, 1 = winner). */
    val placement: Int = 0,
    /** Training dummy (server-side bot). Never shown in lobby lists. */
    val isDummy: Boolean = false,
    /** Deathmatch: seconds until respawn (0 = not waiting). */
    val respawnInSec: Int = 0
)
