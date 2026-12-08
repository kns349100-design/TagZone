package com.tacticalbr.game.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Broadcast over UDP (port 8888) so nearby phones can find a room by its 4-digit code. */
@Serializable
data class UdpDiscoveryPacket(
    val game: String = "TAG_ZONE",
    val hostIp: String,
    val port: Int = 8080,
    val roomCode: String,
    val roomName: String,
    val playerCount: Int
)

/** Client -> host. */
@Serializable
sealed class ClientPacket {

    @Serializable @SerialName("join_lobby")
    data class JoinLobby(
        val playerId: String,
        val name: String,
        val team: Team,
        val weapon: WeaponType,
        val ability: AbilityType,
        val isHost: Boolean = false
    ) : ClientPacket()

    @Serializable @SerialName("update_loadout")
    data class UpdateLoadout(
        val playerId: String,
        val team: Team,
        val weapon: WeaponType,
        val ability: AbilityType
    ) : ClientPacket()

    @Serializable @SerialName("set_ready")
    data class SetReady(val playerId: String, val ready: Boolean) : ClientPacket()

    /** POSITION, sent every 1s (500 ms while moving). */
    @Serializable @SerialName("location_update")
    data class LocationUpdate(
        val playerId: String,
        val lat: Double,
        val lng: Double,
        val azimuth: Float,
        val pitch: Float,
        val accuracyM: Float = 0f,
        val speed: Float = 0f,
        val bearing: Float = 0f,
        val isMock: Boolean = false
    ) : ClientPacket()

    @Serializable @SerialName("fire_event")
    data class FireEvent(
        val shooterId: String,
        val weapon: WeaponType,
        val lat: Double,
        val lng: Double,
        val azimuth: Float,
        val pitch: Float,
        val timestamp: Long,
        val adsActive: Boolean = false,
        val moving: Boolean = false,
        /** Shot counter of this client; the server echoes the last processed one in AmmoSync. */
        val seq: Int = 0
    ) : ClientPacket()

    @Serializable @SerialName("activate_ability")
    data class ActivateAbility(val playerId: String, val ability: AbilityType) : ClientPacket()

    @Serializable @SerialName("revive_progress")
    data class ReviveProgress(val reviverId: String, val targetId: String, val deltaMs: Long) : ClientPacket()

    @Serializable @SerialName("ping_backup")
    data class PingBackup(val playerId: String) : ClientPacket()

    @Serializable @SerialName("start_match_request")
    data class StartMatchRequest(val hostId: String) : ClientPacket()

    /** Host-only: leave the Result screen and reopen the lobby (rematch). */
    @Serializable @SerialName("return_to_lobby")
    data class ReturnToLobby(val hostId: String) : ClientPacket()

    /** Flick-reload: the server validates the timing and finishes the reload itself. */
    @Serializable @SerialName("reload_request")
    data class ReloadRequest(val playerId: String) : ClientPacket()

    /** Host-only lobby settings (mode, difficulty, zone, loot ...). */
    @Serializable @SerialName("configure_room")
    data class ConfigureRoom(val hostId: String, val config: ModeConfig) : ClientPacket()

    /** Training: (re)place the dummy 15 m in front of this player. */
    @Serializable @SerialName("place_dummy")
    data class PlaceDummy(val playerId: String) : ClientPacket()

    /** Phase 3: hit reported by the IR clip on the victim's phone (replaces GPS math). */
    @Serializable @SerialName("ir_hit")
    data class IrHit(val victimId: String, val shooterId: String, val weaponId: String) : ClientPacket()
}

/** Host -> clients. */
@Serializable
sealed class ServerPacket {

    @Serializable @SerialName("game_state_sync")
    data class GameStateSync(
        val isMatchStarted: Boolean,
        val roomCode: String,
        val roomName: String,
        val players: List<Player>,
        val winnerTeam: Team? = null,
        val matchOver: Boolean = false,
        val hostIp: String = "",
        val config: ModeConfig = ModeConfig(),
        /** Loot that is still on the ground (truth for late joiners / reconnects). */
        val loot: List<LootItem> = emptyList(),
        /** Battle Royale solo winner. */
        val winnerId: String? = null,
        val endReason: String = "",
        val hostLeft: Boolean = false
    ) : ServerPacket()

    @Serializable @SerialName("hit_confirmed")
    data class HitConfirmed(
        val shooterId: String,
        val targetId: String,
        val damageDealt: Int,
        val isKnock: Boolean,
        val targetName: String = "",
        val distanceMeters: Int = 0
    ) : ServerPacket()

    @Serializable @SerialName("damage_taken")
    data class DamageTaken(
        val targetId: String,
        val shooterName: String,
        val newHealth: Int,
        val newArmor: Int,
        val damage: Int = 0,
        /** Absolute compass bearing from the victim towards the shooter. */
        val fromBearing: Float = 0f
    ) : ServerPacket()

    @Serializable @SerialName("player_knocked")
    data class PlayerKnocked(
        val targetId: String,
        val targetName: String,
        val shooterName: String,
        val weaponName: String
    ) : ServerPacket()

    @Serializable @SerialName("player_revived")
    data class PlayerRevived(val targetId: String, val reviverName: String) : ServerPacket()

    @Serializable @SerialName("ping_alert")
    data class PingAlert(val playerId: String, val playerName: String, val team: Team) : ServerPacket()

    @Serializable @SerialName("kill_feed_event")
    data class KillFeedEvent(
        val message: String,
        val timestamp: Long,
        val shooterId: String = "",
        val team: Team? = null
    ) : ServerPacket()

    /** To the shooter, once per shot. missMeters = -1 means no enemy was in front of the barrel. */
    @Serializable @SerialName("hit_result")
    data class HitResult(
        val shooterId: String,
        val hit: Boolean,
        val missMeters: Float = -1f,
        val radius: Float = 0f,
        val distance: Float = 0f
    ) : ServerPacket()

    @Serializable @SerialName("zone_state")
    data class ZoneState(
        val centreLat: Double,
        val centreLng: Double,
        val radiusM: Float,
        val nextRadiusM: Float,
        val phase: Int,
        val secondsToShrink: Int,
        val shrinking: Boolean = false,
        val damagePerSec: Int = 0
    ) : ServerPacket()

    @Serializable @SerialName("loot_spawn")
    data class LootSpawn(val items: List<LootItem>) : ServerPacket()

    @Serializable @SerialName("loot_claimed")
    data class LootClaimed(
        val lootId: Int,
        val playerId: String,
        val playerName: String,
        val kind: LootType,
        val weapon: WeaponType? = null
    ) : ServerPacket()

    /** Server-authoritative ammo of ONE player (sent to that player only). */
    @Serializable @SerialName("ammo_sync")
    data class AmmoSync(
        val playerId: String,
        val ammo: Int,
        val spare: Int,
        val reloading: Boolean = false,
        val lastSeq: Int = 0,
        val weapon: WeaponType = WeaponType.AK47
    ) : ServerPacket()

    @Serializable @SerialName("rejected")
    data class Rejected(val reason: String) : ServerPacket()
}

object PacketJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "type"
    }
}
