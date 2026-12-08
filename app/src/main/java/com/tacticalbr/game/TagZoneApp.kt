package com.tacticalbr.game

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*
import kotlin.random.Random

// ============================================================================
// 1. FUTURE-PROOF HARDWARE & UI SEAMS
// ============================================================================

sealed interface TacticalInputEvent {
    data class Fire(val adsActive: Boolean, val moving: Boolean) : TacticalInputEvent
    data object Reload : TacticalInputEvent
    data object ActivateAbility : TacticalInputEvent
    data object MarkPing : TacticalInputEvent
    data class ReviveHold(val holding: Boolean) : TacticalInputEvent
}

interface InputProvider {
    val events: StateFlow<TacticalInputEvent?>
    fun emitEvent(event: TacticalInputEvent)
}

interface AimingProvider {
    val azimuthDeg: StateFlow<Float>
    val pitchDeg: StateFlow<Float>
    val adsActive: StateFlow<Boolean>
    fun start()
    fun stop()
}

interface HudSink {
    fun renderSnapshot(stateJson: String)
    fun showHitToast(hitResult: HitResult)
    fun playFeedback(cue: AudioHapticCue)
}

enum class AudioHapticCue {
    SHOT_AK47, SHOT_AWM, SHOT_M4A1, SHOT_MP40, SHOT_M1887,
    EMPTY_CLICK, MAG_RELOAD, HIT_CONFIRM, DAMAGE_IMPACT,
    KNOCKED_ALERT, REVIVE_DONE, ABILITY_ACTIVE, ZONE_WARNING,
    LOOT_PICKUP, COUNTDOWN_BEEP
}

// ============================================================================
// 2. DATA-DRIVEN WEAPONS, ABILITIES, MODES & PRESETS
// ============================================================================

enum class FireMode { AUTO, SINGLE, BURST }

@Serializable
data class WeaponSpec(
    val id: String,
    val name: String,
    val fireMode: FireMode,
    val damage: Int,
    val magSize: Int,
    val spareMags: Int,
    val fireRateMs: Long,
    val reloadMs: Long,
    val rangeM: Double,
    val rWeapon: Double,
    val bulletSpeedMps: Double,
    val recoilKickDeg: Double,
    val maxSpreadDeg: Double,
    val spreadDecayDegPerSec: Double,
    val soundKey: String
)

object WeaponCatalog {
    val ALL: Map<String, WeaponSpec> = listOf(
        WeaponSpec("AK-47", "AK-47", FireMode.AUTO, 25, 30, 4, 120L, 1800L, 50.0, 5.0, 80.0, 2.2, 6.0, 4.5, "ak47_shot"),
        WeaponSpec("AWM", "AWM", FireMode.SINGLE, 90, 5, 4, 1500L, 2400L, 100.0, 3.5, 150.0, 4.5, 8.0, 3.0, "awm_shot"),
        WeaponSpec("M4A1", "M4A1", FireMode.AUTO, 22, 30, 4, 105L, 1650L, 55.0, 5.0, 85.0, 1.6, 4.8, 5.0, "m4a1_shot"),
        WeaponSpec("MP40", "MP40", FireMode.AUTO, 18, 32, 4, 80L, 1400L, 35.0, 6.0, 70.0, 1.4, 5.5, 5.5, "mp40_shot"),
        WeaponSpec("M1887", "M1887", FireMode.SINGLE, 85, 2, 8, 650L, 1900L, 15.0, 8.0, 50.0, 5.0, 9.0, 4.0, "m1887_shot")
    ).associateBy { it.id }

    fun get(id: String): WeaponSpec = ALL[id] ?: ALL.getValue("AK-47")
}

@Serializable
enum class AbilityType(val displayName: String, val durationMs: Long, val cooldownMs: Long = 25_000L) {
    MEDIC_AURA("Medic Aura", 5_000L),
    KINETIC_SHIELD("Kinetic Shield", 6_000L),
    EMP_JAMMER("EMP Jammer", 4_000L),
    RADAR_PULSE("Radar Pulse", 5_000L)
}

@Serializable
enum class GameModeType {
    DUEL_1V1,
    SQUAD_2V2,
    ELIMINATION,
    DEATHMATCH,
    BATTLE_ROYALE,
    CUSTOM,
    TRAINING
}

@Serializable
enum class DifficultyPreset(val multiplier: Double) {
    EASY(1.6),
    NORMAL(1.0),
    HARD(0.6)
}

@Serializable
enum class TeamId { ALPHA, BRAVO, SOLO }

@Serializable
enum class LifeStatus { ALIVE, KNOCKED, DEAD }

@Serializable
data class ModeConfig(
    val mode: GameModeType = GameModeType.DUEL_1V1,
    val difficulty: DifficultyPreset = DifficultyPreset.NORMAL,
    val initialZoneRadiusM: Double = 120.0,
    val lootEnabled: Boolean = true,
    val startingHp: Int = 100,
    val startingArmor: Int = 50,
    val scoreLimit: Int = 20,
    val startingWeaponId: String = "AK-47",
    val customRoomCode: String = ""
)

// ============================================================================
// 3. ZERO-IP LAN / HOTSPOT UDP DISCOVERY MANAGER
// ============================================================================

object RoomDiscoveryManager {
    private const val DISCOVERY_PORT = 8899
    private var broadcasterJob: Job? = null

    fun getAllLocalIpv4s(): List<String> {
        val list = mutableListOf<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        addr.hostAddress?.let { list.add(it) }
                    }
                }
            }
        }
        return list.distinct()
    }

    fun getPrimaryLocalIp(): String {
        val ips = getAllLocalIpv4s()
        return ips.firstOrNull { it.startsWith("192.168.43.") }
            ?: ips.firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("172.") }
            ?: "192.168.43.1"
    }

    fun startBroadcasting(scope: CoroutineScope, roomCodeProvider: () -> String, wsPort: Int = 8765) {
        stopBroadcasting()
        broadcasterJob = scope.launch(Dispatchers.IO) {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply { broadcast = true }
                while (isActive) {
                    val code = roomCodeProvider().trim().uppercase()
                    if (code.isNotEmpty()) {
                        val ips = getAllLocalIpv4s().ifEmpty { listOf("192.168.43.1") }
                        val primaryIp = getPrimaryLocalIp()
                        val payload = "TAGZONE_HOST|$code|$primaryIp|$wsPort".toByteArray(Charsets.UTF_8)
                        val broadcastTargets = buildSet {
                            add("255.255.255.255")
                            add("192.168.43.255")
                            add("192.168.137.255")
                            ips.forEach { ip ->
                                if (ip.contains(".")) add(ip.substringBeforeLast(".") + ".255")
                            }
                        }
                        for (target in broadcastTargets) {
                            runCatching {
                                val pkt = DatagramPacket(
                                    payload,
                                    payload.size,
                                    InetAddress.getByName(target),
                                    DISCOVERY_PORT
                                )
                                socket.send(pkt)
                            }
                        }
                    }
                    delay(350L)
                }
            } catch (_: Exception) {
            } finally {
                socket?.close()
            }
        }
    }

    fun stopBroadcasting() {
        broadcasterJob?.cancel()
        broadcasterJob = null
    }

    suspend fun discoverHostIpByCode(context: Context, targetCode: String, timeoutMs: Long = 3500L): String? =
        withContext(Dispatchers.IO) {
            val cleanTarget = targetCode.trim().uppercase()
            if (cleanTarget.isEmpty()) return@withContext null

            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = runCatching {
                wifi?.createMulticastLock("tagzone_udp")?.apply {
                    setReferenceCounted(true)
                    acquire()
                }
            }.getOrNull()

            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(DISCOVERY_PORT).apply {
                    reuseAddress = true
                    soTimeout = 300
                }
                val buf = ByteArray(512)
                val endAt = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < endAt) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val msg = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val parts = msg.split("|")
                        if (parts.size >= 4 && parts[0] == "TAGZONE_HOST") {
                            val code = parts[1].trim().uppercase()
                            if (code == cleanTarget) {
                                return@withContext packet.address.hostAddress ?: parts[2]
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            } finally {
                socket?.close()
                runCatching { if (lock?.isHeld == true) lock.release() }
            }
            return@withContext null
        }
}

// ============================================================================
// 4. NETWORK PROTOCOL
// ============================================================================

val TagZoneJson = Json {
    classDiscriminator = "type"
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
sealed class NetPacket {

    @Serializable
    @SerialName("join_room")
    data class JoinRoom(
        val roomCode: String,
        val playerId: String,
        val name: String,
        val preferredTeam: TeamId = TeamId.ALPHA
    ) : NetPacket()

    @Serializable
    @SerialName("swap_team")
    data class SwapTeam(
        val targetPlayerId: String,
        val newTeam: TeamId
    ) : NetPacket()

    @Serializable
    @SerialName("update_config")
    data class UpdateConfig(
        val config: ModeConfig
    ) : NetPacket()

    @Serializable
    @SerialName("start_match")
    data class StartMatch(
        val config: ModeConfig = ModeConfig()
    ) : NetPacket()

    @Serializable
    @SerialName("location_update")
    data class LocationUpdate(
        val playerId: String,
        val lat: Double,
        val lng: Double,
        val accuracyM: Float = 5f,
        val speed: Float = 0f,
        val bearing: Float = 0f,
        val azimuth: Float = 0f,
        val isMock: Boolean = false,
        val timestampMs: Long = System.currentTimeMillis()
    ) : NetPacket()

    @Serializable
    @SerialName("fire_event")
    data class FireEvent(
        val playerId: String,
        val azimuth: Float,
        val adsActive: Boolean = false,
        val moving: Boolean = false,
        val weaponId: String = "AK-47"
    ) : NetPacket()

    @Serializable
    @SerialName("reload_request")
    data class ReloadRequest(
        val playerId: String,
        val weaponId: String
    ) : NetPacket()

    @Serializable
    @SerialName("select_loadout")
    data class SelectLoadout(
        val playerId: String,
        val weaponId: String,
        val ability: AbilityType
    ) : NetPacket()

    @Serializable
    @SerialName("use_ability")
    data class UseAbility(
        val playerId: String
    ) : NetPacket()

    @Serializable
    @SerialName("revive_tick")
    data class ReviveTick(
        val medicId: String,
        val holding: Boolean
    ) : NetPacket()

    @Serializable
    @SerialName("ping_marker")
    data class PingMarker(
        val playerId: String,
        val lat: Double,
        val lng: Double
    ) : NetPacket()

    @Serializable
    @SerialName("join_ack")
    data class JoinAck(
        val accepted: Boolean,
        val reason: String = "",
        val roomCode: String = "",
        val playerId: String = ""
    ) : NetPacket()

    @Serializable
    @SerialName("countdown")
    data class Countdown(
        val secondsLeft: Int,
        val go: Boolean = false
    ) : NetPacket()

    @Serializable
    @SerialName("hit_result")
    data class HitResultPacket(
        val shooterId: String,
        val result: HitResult
    ) : NetPacket()

    @Serializable
    @SerialName("ammo_sync")
    data class AmmoSync(
        val playerId: String,
        val weaponId: String,
        val magAmmo: Int,
        val spareAmmo: Int,
        val reloading: Boolean
    ) : NetPacket()

    @Serializable
    @SerialName("zone_state")
    data class ZoneStatePacket(
        val zone: ZoneState
    ) : NetPacket()

    @Serializable
    @SerialName("loot_spawn")
    data class LootSpawn(
        val items: List<LootItem>
    ) : NetPacket()

    @Serializable
    @SerialName("loot_claimed")
    data class LootClaimed(
        val lootId: String,
        val claimedByPlayerId: String,
        val lootType: LootType
    ) : NetPacket()

    @Serializable
    @SerialName("game_state_sync")
    data class GameStateSync(
        val roomCode: String,
        val phase: MatchPhase,
        val config: ModeConfig,
        val players: List<PlayerState>,
        val zone: ZoneState? = null,
        val loot: List<LootItem> = emptyList(),
        val killFeed: List<String> = emptyList(),
        val winnerBanner: String? = null
    ) : NetPacket()
}

@Serializable
enum class MatchPhase { LOBBY, COUNTDOWN, IN_MATCH, RESULT, HOST_LEFT }

@Serializable
data class HitResult(
    val missMeters: Double,
    val radius: Double,
    val distance: Double,
    val hit: Boolean,
    val damageDealt: Int = 0,
    val victimName: String = "",
    val victimKnocked: Boolean = false
)

@Serializable
data class ZoneState(
    val centreLat: Double,
    val centreLng: Double,
    val radiusM: Double,
    val nextRadiusM: Double,
    val phase: Int,
    val secondsToShrink: Int,
    val isShrinking: Boolean
)

@Serializable
enum class LootType { MEDKIT, ARMOR_PLATE, AMMO_PACK, WEAPON_CRATE }

@Serializable
data class LootItem(
    val id: String,
    val lat: Double,
    val lng: Double,
    val type: LootType,
    val weaponId: String? = null
)

@Serializable
data class PlayerState(
    val id: String,
    val name: String,
    val team: TeamId,
    val status: LifeStatus = LifeStatus.ALIVE,
    val hp: Int = 100,
    val maxHp: Int = 100,
    val armor: Int = 50,
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val accuracyM: Float = 5f,
    val speedMps: Float = 0f,
    val bearingDeg: Float = 0f,
    val azimuthDeg: Float = 0f,
    val lastLocationMs: Long = 0L,
    val weaponId: String = "AK-47",
    val magAmmo: Int = 30,
    val spareAmmo: Int = 120,
    val reloadingUntilMs: Long = 0L,
    val ability: AbilityType = AbilityType.MEDIC_AURA,
    val abilityActiveUntilMs: Long = 0L,
    val abilityCooldownUntilMs: Long = 0L,
    val empJammedUntilMs: Long = 0L,
    val knockedAtMs: Long = 0L,
    val respawnAtMs: Long = 0L,
    val reviveProgressMs: Long = 0L,
    val kills: Int = 0,
    val deaths: Int = 0,
    val damageDealt: Int = 0,
    val currentSpreadDeg: Double = 0.0,
    val lastShotMs: Long = 0L,
    val mockFlagged: Boolean = false,
    val disconnectedAtMs: Long? = null,
    val isBot: Boolean = false
)

// ============================================================================
// 5. BALLISTICS, GEO-MATH, DEAD RECKONING & HIT-CIRCLE ENGINE
// ============================================================================

object BallisticsMath {
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun haversineMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val a = sin(dLat / 2).pow(2) + cos(rLat1) * cos(rLat2) * sin(dLng / 2).pow(2)
        return 2.0 * EARTH_RADIUS_M * asin(min(1.0, sqrt(a)))
    }

    fun initialBearingDeg(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val dLng = Math.toRadians(lng2 - lng1)
        val y = sin(dLng) * cos(rLat2)
        val x = cos(rLat1) * sin(rLat2) - sin(rLat1) * cos(rLat2) * cos(dLng)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    fun signedAngleDeg(targetDeg: Double, sourceDeg: Double): Double {
        return ((targetDeg - sourceDeg + 540.0) % 360.0) - 180.0
    }

    fun destinationPoint(lat: Double, lng: Double, bearingDeg: Double, distanceM: Double): Pair<Double, Double> {
        if (distanceM <= 0.001) return lat to lng
        val angDist = distanceM / EARTH_RADIUS_M
        val brng = Math.toRadians(bearingDeg)
        val rLat1 = Math.toRadians(lat)
        val rLng1 = Math.toRadians(lng)

        val rLat2 = asin(sin(rLat1) * cos(angDist) + cos(rLat1) * sin(angDist) * cos(brng))
        val rLng2 = rLng1 + atan2(
            sin(brng) * sin(angDist) * cos(rLat1),
            cos(angDist) - sin(rLat1) * sin(rLat2)
        )
        return Math.toDegrees(rLat2) to Math.toDegrees(rLng2)
    }

    fun extrapolateVictimPosition(victim: PlayerState, evalTimeMs: Long): Pair<Double, Double>? {
        if (victim.isBot) return victim.lat to victim.lng
        val ageSec = (evalTimeMs - victim.lastLocationMs) / 1000.0
        if (ageSec < 0.0 || ageSec <= 1.0) return victim.lat to victim.lng
        if (ageSec > 3.0) return null
        val clampedSpeed = victim.speedMps.coerceIn(0f, 12f).toDouble()
        return destinationPoint(victim.lat, victim.lng, victim.bearingDeg.toDouble(), clampedSpeed * ageSec)
    }

    fun computeEffectiveRadius(
        weapon: WeaponSpec,
        difficulty: DifficultyPreset,
        adsActive: Boolean,
        moving: Boolean,
        shooterAccM: Float,
        victimAccM: Float
    ): Double {
        val stanceFactor = when {
            adsActive -> 0.7
            moving -> 1.3
            else -> 1.0
        }
        val raw = (weapon.rWeapon * difficulty.multiplier * stanceFactor) +
            0.25 * (shooterAccM.coerceAtMost(40f) + victimAccM.coerceAtMost(40f))
        return raw.coerceIn(2.0, 12.0)
    }

    fun computeFalloffDamage(baseDamage: Int, distanceM: Double, maxRangeM: Double): Int {
        if (distanceM <= maxRangeM * 0.5) return baseDamage
        if (distanceM >= maxRangeM) return (baseDamage * 0.6).roundToInt()
        val t = (distanceM - maxRangeM * 0.5) / (maxRangeM * 0.5)
        val factor = 1.0 - 0.4 * t.coerceIn(0.0, 1.0)
        return (baseDamage * factor).roundToInt().coerceAtLeast(1)
    }

    fun evaluateShotAgainstCandidate(
        shooterLat: Double,
        shooterLng: Double,
        shooterAccM: Float,
        shotAzimuthDeg: Double,
        adsActive: Boolean,
        moving: Boolean,
        weapon: WeaponSpec,
        difficulty: DifficultyPreset,
        victim: PlayerState,
        evalTimeMs: Long
    ): HitResult? {
        val pos = extrapolateVictimPosition(victim, evalTimeMs) ?: return null
        val (vLat, vLng) = pos
        val d = haversineMeters(shooterLat, shooterLng, vLat, vLng)
        val bearing = initialBearingDeg(shooterLat, shooterLng, vLat, vLng)
        val err = abs(signedAngleDeg(bearing, shotAzimuthDeg))
        val radius = computeEffectiveRadius(weapon, difficulty, adsActive, moving, shooterAccM, victim.accuracyM)
        val maxRange = if (adsActive) weapon.rangeM * 1.15 else weapon.rangeM

        if (err >= 90.0) {
            return HitResult(missMeters = d, radius = radius, distance = d, hit = false, victimName = victim.name)
        }
        val missMeters = d * sin(Math.toRadians(err))
        val isHit = d <= maxRange && missMeters <= radius
        val dmg = if (isHit) computeFalloffDamage(weapon.damage, d, maxRange) else 0
        return HitResult(
            missMeters = (missMeters * 100.0).roundToInt() / 100.0,
            radius = (radius * 100.0).roundToInt() / 100.0,
            distance = (d * 10.0).roundToInt() / 10.0,
            hit = isHit,
            damageDealt = dmg,
            victimName = victim.name
        )
    }
}

// ============================================================================
// 6. AUTHORITATIVE GAME SERVER (HOST ENGINE + KTOR WEBSOCKET + CUSTOM CODE)
// ============================================================================

class AuthoritativeGameServer(
    private val scope: CoroutineScope,
    private val onHostLog: (String) -> Unit = {}
) {
    private val stateMutex = Mutex()
    private var serverEngine: ApplicationEngine? = null
    private val sessions = ConcurrentHashMap<String, DefaultWebSocketServerSession>()

    @Volatile
    private var roomCode: String = generateRoomCode()
    private var phase: MatchPhase = MatchPhase.LOBBY
    private var config: ModeConfig = ModeConfig()
    private val players = LinkedHashMap<String, PlayerState>()
    private var zoneState: ZoneState? = null
    private val lootItems = mutableListOf<LootItem>()
    private val lootProximityTimers = ConcurrentHashMap<String, Long>()
    private val killFeed = ArrayDeque<String>()

    private var tickJob: Job? = null
    private var countdownJob: Job? = null

    fun getRoomCode(): String = roomCode

    fun startServer(port: Int = 8765, customCode: String = "") {
        val cleanCustom = sanitizeCode(customCode)
        if (cleanCustom.length in 4..6) {
            roomCode = cleanCustom
        } else if (serverEngine == null) {
            roomCode = generateRoomCode()
        }

        if (serverEngine == null) {
            serverEngine = embeddedServer(CIO, port = port) {
                install(WebSockets) {
                    pingPeriod = Duration.ofSeconds(10)
                    timeout = Duration.ofSeconds(30)
                    maxFrameSize = Long.MAX_VALUE
                }
                routing {
                    webSocket("/tagzone") {
                        var boundPlayerId: String? = null
                        try {
                            for (frame in incoming) {
                                if (frame is Frame.Text) {
                                    val text = frame.readText()
                                    val packet = runCatching {
                                        TagZoneJson.decodeFromString(NetPacket.serializer(), text)
                                    }.getOrNull() ?: continue

                                    if (packet is NetPacket.JoinRoom) {
                                        boundPlayerId = packet.playerId
                                        sessions[packet.playerId] = this
                                    }
                                    handleClientPacket(packet, this)
                                }
                            }
                        } catch (_: ClosedReceiveChannelException) {
                        } finally {
                            boundPlayerId?.let { pid ->
                                sessions.remove(pid)
                                onPlayerDisconnected(pid)
                            }
                        }
                    }
                }
            }.start(wait = false)
            startAuthoritativeLoop()
        }

        RoomDiscoveryManager.startBroadcasting(scope, { roomCode }, port)
        onHostLog("Host WebSocket server started on port $port | Room $roomCode")
    }

    fun stopServer() {
        RoomDiscoveryManager.stopBroadcasting()
        tickJob?.cancel()
        countdownJob?.cancel()
        scope.launch {
            broadcast(GameStateSyncSnapshot(MatchPhase.HOST_LEFT, "Host ended the session"))
            serverEngine?.stop(200, 500)
            serverEngine = null
            sessions.clear()
        }
    }

    private suspend fun handleClientPacket(packet: NetPacket, sender: DefaultWebSocketServerSession?) {
        when (packet) {
            is NetPacket.JoinRoom -> {
                var rejectReason: String? = null
                stateMutex.withLock {
                    val incomingCode = sanitizeCode(packet.roomCode)
                    if (incomingCode != sanitizeCode(roomCode)) {
                        rejectReason = "Wrong code ($incomingCode)"
                    } else if (config.mode == GameModeType.DUEL_1V1 && !players.containsKey(packet.playerId) && players.size >= 2) {
                        rejectReason = "1v1 Room is full (2/2)"
                    } else {
                        val existing = players[packet.playerId]
                        if (existing != null) {
                            players[packet.playerId] = existing.copy(disconnectedAtMs = null, name = packet.name)
                        } else {
                            val assignedTeam = when (config.mode) {
                                GameModeType.BATTLE_ROYALE -> TeamId.SOLO
                                GameModeType.DUEL_1V1 -> {
                                    val alphaCount = players.values.count { it.team == TeamId.ALPHA }
                                    if (alphaCount == 0) TeamId.ALPHA else TeamId.BRAVO
                                }
                                else -> {
                                    val alphaCount = players.values.count { it.team == TeamId.ALPHA }
                                    val bravoCount = players.values.count { it.team == TeamId.BRAVO }
                                    if (alphaCount <= bravoCount) TeamId.ALPHA else TeamId.BRAVO
                                }
                            }
                            val w = WeaponCatalog.get(config.startingWeaponId)
                            players[packet.playerId] = PlayerState(
                                id = packet.playerId,
                                name = packet.name,
                                team = assignedTeam,
                                hp = config.startingHp,
                                maxHp = config.startingHp,
                                armor = config.startingArmor,
                                weaponId = w.id,
                                magAmmo = w.magSize,
                                spareAmmo = w.magSize * w.spareMags,
                                lastLocationMs = System.currentTimeMillis()
                            )
                        }
                    }
                }
                if (rejectReason != null) {
                    sender?.sendPacket(NetPacket.JoinAck(accepted = false, reason = rejectReason!!))
                    return
                }
                sender?.sendPacket(NetPacket.JoinAck(accepted = true, roomCode = roomCode, playerId = packet.playerId))
                broadcastSnapshot()
            }

            is NetPacket.SwapTeam -> {
                stateMutex.withLock {
                    if (phase != MatchPhase.LOBBY) return
                    val target = players[packet.targetPlayerId] ?: return
                    if (config.mode == GameModeType.DUEL_1V1) {
                        // In 1v1, swap both players cleanly so each side has 1 player
                        val other = players.values.firstOrNull { it.id != target.id }
                        players[target.id] = target.copy(team = packet.newTeam)
                        if (other != null) {
                            val opposite = if (packet.newTeam == TeamId.ALPHA) TeamId.BRAVO else TeamId.ALPHA
                            players[other.id] = other.copy(team = opposite)
                        }
                    } else {
                        players[packet.targetPlayerId] = target.copy(team = packet.newTeam)
                    }
                }
                broadcastSnapshot()
            }

            is NetPacket.UpdateConfig -> {
                stateMutex.withLock {
                    if (phase != MatchPhase.LOBBY) return
                    config = packet.config
                    val cleanCustom = sanitizeCode(config.customRoomCode)
                    if (cleanCustom.length in 4..6) {
                        roomCode = cleanCustom
                    }
                    players.replaceAll { _, p ->
                        val w = WeaponCatalog.get(config.startingWeaponId)
                        p.copy(
                            hp = config.startingHp,
                            maxHp = config.startingHp,
                            armor = config.startingArmor,
                            weaponId = w.id,
                            magAmmo = w.magSize,
                            spareAmmo = w.magSize * w.spareMags
                        )
                    }
                }
                broadcastSnapshot()
            }

            is NetPacket.SelectLoadout -> {
                stateMutex.withLock {
                    val p = players[packet.playerId] ?: return
                    val w = WeaponCatalog.get(packet.weaponId)
                    players[packet.playerId] = p.copy(
                        weaponId = w.id,
                        magAmmo = w.magSize,
                        spareAmmo = w.magSize * w.spareMags,
                        ability = packet.ability
                    )
                }
                broadcastSnapshot()
            }

            is NetPacket.StartMatch -> {
                val valid = stateMutex.withLock {
                    config = packet.config
                    if (config.mode == GameModeType.TRAINING) {
                        spawnTrainingDummyLocked()
                        true
                    } else if (config.mode == GameModeType.BATTLE_ROYALE) {
                        players.size >= 1
                    } else {
                        val hasAlpha = players.values.any { it.team == TeamId.ALPHA }
                        val hasBravo = players.values.any { it.team == TeamId.BRAVO }
                        hasAlpha && hasBravo
                    }
                }
                if (!valid) return
                runCountdownAndBegin()
            }

            is NetPacket.LocationUpdate -> {
                stateMutex.withLock {
                    val p = players[packet.playerId] ?: return
                    if (packet.isMock) {
                        players[packet.playerId] = p.copy(mockFlagged = true)
                        return
                    }
                    if (packet.accuracyM > 40f && p.lastLocationMs > 0L) {
                        players[packet.playerId] = p.copy(azimuthDeg = packet.azimuth, accuracyM = packet.accuracyM)
                        return
                    }
                    val alpha = (1.0 / (1.0 + packet.accuracyM / 5.0)).coerceIn(0.25, 0.85)
                    val smoothLat = if (p.lat == 0.0) packet.lat else p.lat + alpha * (packet.lat - p.lat)
                    val smoothLng = if (p.lng == 0.0) packet.lng else p.lng + alpha * (packet.lng - p.lng)
                    val clampedSpeed = packet.speed.coerceIn(0f, 12f)

                    players[packet.playerId] = p.copy(
                        lat = smoothLat,
                        lng = smoothLng,
                        accuracyM = packet.accuracyM,
                        speedMps = clampedSpeed,
                        bearingDeg = packet.bearing,
                        azimuthDeg = packet.azimuth,
                        lastLocationMs = System.currentTimeMillis(),
                        mockFlagged = false
                    )
                }
            }

            is NetPacket.FireEvent -> handleFireEvent(packet)

            is NetPacket.ReloadRequest -> {
                val sync = stateMutex.withLock {
                    val p = players[packet.playerId] ?: return
                    val w = WeaponCatalog.get(p.weaponId)
                    val now = System.currentTimeMillis()
                    if (now < p.reloadingUntilMs || p.magAmmo >= w.magSize || p.spareAmmo <= 0) return
                    val updated = p.copy(reloadingUntilMs = now + w.reloadMs)
                    players[packet.playerId] = updated
                    NetPacket.AmmoSync(p.id, p.weaponId, p.magAmmo, p.spareAmmo, reloading = true)
                }
                sendToPlayer(packet.playerId, sync)
            }

            is NetPacket.UseAbility -> {
                stateMutex.withLock {
                    val now = System.currentTimeMillis()
                    val p = players[packet.playerId] ?: return
                    if (p.status != LifeStatus.ALIVE || now < p.abilityCooldownUntilMs) return
                    players[packet.playerId] = p.copy(
                        abilityActiveUntilMs = now + p.ability.durationMs,
                        abilityCooldownUntilMs = now + p.ability.cooldownMs
                    )
                    if (p.ability == AbilityType.EMP_JAMMER) {
                        players.replaceAll { _, other ->
                            if (other.id != p.id && other.team != p.team &&
                                BallisticsMath.haversineMeters(p.lat, p.lng, other.lat, other.lng) <= 15.0
                            ) {
                                other.copy(empJammedUntilMs = now + p.ability.durationMs)
                            } else other
                        }
                    }
                }
                broadcastSnapshot()
            }

            is NetPacket.ReviveTick -> {
                stateMutex.withLock {
                    val medic = players[packet.medicId] ?: return
                    if (medic.status != LifeStatus.ALIVE) return
                    val downedAlly = players.values.firstOrNull { ally ->
                        ally.id != medic.id &&
                            ally.team == medic.team &&
                            ally.status == LifeStatus.KNOCKED &&
                            BallisticsMath.haversineMeters(medic.lat, medic.lng, ally.lat, ally.lng) <= 5.0
                    } ?: return

                    if (!packet.holding) {
                        players[downedAlly.id] = downedAlly.copy(reviveProgressMs = 0L)
                    } else {
                        val nextProgress = downedAlly.reviveProgressMs + 500L
                        if (nextProgress >= 4_000L) {
                            players[downedAlly.id] = downedAlly.copy(
                                status = LifeStatus.ALIVE,
                                hp = (downedAlly.maxHp * 0.4).roundToInt(),
                                reviveProgressMs = 0L
                            )
                            pushKillFeed("${medic.name} revived ${downedAlly.name}")
                        } else {
                            players[downedAlly.id] = downedAlly.copy(reviveProgressMs = nextProgress)
                        }
                    }
                }
            }

            is NetPacket.PingMarker -> broadcastSnapshot()
            else -> Unit
        }
    }

    private suspend fun handleFireEvent(packet: NetPacket.FireEvent) {
        val scheduledImpact: ScheduledShot? = stateMutex.withLock {
            if (phase != MatchPhase.IN_MATCH) return
            val now = System.currentTimeMillis()
            val shooter = players[packet.playerId] ?: return
            if (shooter.status != LifeStatus.ALIVE || shooter.mockFlagged) return
            if (now < shooter.empJammedUntilMs || now < shooter.reloadingUntilMs) return

            val weapon = WeaponCatalog.get(shooter.weaponId)
            if (now - shooter.lastShotMs < (weapon.fireRateMs * 0.85).toLong()) return
            if (shooter.magAmmo <= 0) return

            val dtSec = ((now - shooter.lastShotMs).coerceAtLeast(0L)) / 1000.0
            val decayedSpread = max(0.0, shooter.currentSpreadDeg - weapon.spreadDecayDegPerSec * dtSec)
            val kick = Random.nextDouble(0.5, weapon.recoilKickDeg.coerceAtLeast(0.6))
            val spreadSign = if (Random.nextBoolean()) 1.0 else -1.0
            val effectiveAzimuth = (packet.azimuth + spreadSign * (decayedSpread + kick * 0.5) + 360.0) % 360.0
            val nextSpread = min(weapon.maxSpreadDeg, decayedSpread + kick * 0.6)

            val updatedShooter = shooter.copy(
                magAmmo = shooter.magAmmo - 1,
                lastShotMs = now,
                currentSpreadDeg = nextSpread,
                azimuthDeg = packet.azimuth
            )
            players[shooter.id] = updatedShooter

            val enemies = players.values.filter {
                it.id != shooter.id &&
                    it.status == LifeStatus.ALIVE &&
                    (config.mode == GameModeType.BATTLE_ROYALE || it.team != shooter.team)
            }

            var bestCandidate: PlayerState? = null
            var bestScore = Double.POSITIVE_INFINITY
            var bestDistance = Double.POSITIVE_INFINITY

            for (enemy in enemies) {
                val check = BallisticsMath.evaluateShotAgainstCandidate(
                    shooterLat = updatedShooter.lat,
                    shooterLng = updatedShooter.lng,
                    shooterAccM = updatedShooter.accuracyM,
                    shotAzimuthDeg = effectiveAzimuth,
                    adsActive = packet.adsActive,
                    moving = packet.moving,
                    weapon = weapon,
                    difficulty = config.difficulty,
                    victim = enemy,
                    evalTimeMs = now
                ) ?: continue

                if (check.hit) {
                    val score = check.missMeters / check.radius
                    if (score < bestScore - 1e-6 || (abs(score - bestScore) <= 1e-6 && check.distance < bestDistance)) {
                        bestScore = score
                        bestDistance = check.distance
                        bestCandidate = enemy
                    }
                }
            }

            val targetDistance = bestCandidate?.let {
                BallisticsMath.haversineMeters(updatedShooter.lat, updatedShooter.lng, it.lat, it.lng)
            } ?: 20.0
            val impactDelayMs = ((targetDistance / weapon.bulletSpeedMps) * 1000.0).toLong().coerceIn(20L, 2000L)

            ScheduledShot(
                shooterId = updatedShooter.id,
                shooterLat = updatedShooter.lat,
                shooterLng = updatedShooter.lng,
                shooterAccM = updatedShooter.accuracyM,
                fixedAzimuthDeg = effectiveAzimuth,
                adsActive = packet.adsActive,
                moving = packet.moving,
                weapon = weapon,
                candidateIds = enemies.map { it.id },
                impactDelayMs = impactDelayMs
            )
        }

        val shot = scheduledImpact ?: return
        players[shot.shooterId]?.let { s ->
            sendToPlayer(s.id, NetPacket.AmmoSync(s.id, s.weaponId, s.magAmmo, s.spareAmmo, reloading = false))
        }

        scope.launch {
            delay(shot.impactDelayMs)
            resolveScheduledShot(shot)
        }
    }

    private suspend fun resolveScheduledShot(shot: ScheduledShot) {
        val outcome: Pair<String, HitResult>? = stateMutex.withLock {
            if (phase != MatchPhase.IN_MATCH) return
            val impactTime = System.currentTimeMillis()
            val shooter = players[shot.shooterId] ?: return

            var bestHit: Pair<PlayerState, HitResult>? = null
            var bestScore = Double.POSITIVE_INFINITY
            var closestMiss: HitResult? = null

            for (cid in shot.candidateIds) {
                val victim = players[cid] ?: continue
                if (victim.status != LifeStatus.ALIVE) continue
                val res = BallisticsMath.evaluateShotAgainstCandidate(
                    shooterLat = shot.shooterLat,
                    shooterLng = shot.shooterLng,
                    shooterAccM = shot.shooterAccM,
                    shotAzimuthDeg = shot.fixedAzimuthDeg,
                    adsActive = shot.adsActive,
                    moving = shot.moving,
                    weapon = shot.weapon,
                    difficulty = config.difficulty,
                    victim = victim,
                    evalTimeMs = impactTime
                ) ?: continue

                if (res.hit) {
                    val score = res.missMeters / res.radius
                    if (score < bestScore) {
                        bestScore = score
                        bestHit = victim to res
                    }
                } else if (closestMiss == null || res.missMeters < closestMiss.missMeters) {
                    closestMiss = res
                }
            }

            if (bestHit != null) {
                val (victim, rawHit) = bestHit
                val shieldActive = impactTime < victim.abilityActiveUntilMs && victim.ability == AbilityType.KINETIC_SHIELD
                val finalDamage = if (shieldActive) (rawHit.damageDealt * 0.5).roundToInt().coerceAtLeast(1) else rawHit.damageDealt

                val armorAbsorbed = min(victim.armor, finalDamage)
                val hpDamage = finalDamage - armorAbsorbed
                val newArmor = victim.armor - armorAbsorbed
                val newHp = (victim.hp - hpDamage).coerceAtLeast(0)

                val knocked = newHp == 0
                val nextStatus = when {
                    !knocked -> LifeStatus.ALIVE
                    config.mode == GameModeType.DEATHMATCH || config.mode == GameModeType.TRAINING || config.mode == GameModeType.DUEL_1V1 -> LifeStatus.DEAD
                    else -> LifeStatus.KNOCKED
                }

                players[victim.id] = victim.copy(
                    hp = if (victim.isBot && knocked) victim.maxHp else newHp,
                    armor = newArmor,
                    status = if (victim.isBot) LifeStatus.ALIVE else nextStatus,
                    knockedAtMs = if (knocked) impactTime else victim.knockedAtMs,
                    respawnAtMs = if (knocked && config.mode == GameModeType.DEATHMATCH) impactTime + 5_000L else 0L,
                    deaths = if (knocked) victim.deaths + 1 else victim.deaths
                )

                players[shooter.id] = shooter.copy(
                    kills = if (knocked) shooter.kills + 1 else shooter.kills,
                    damageDealt = shooter.damageDealt + finalDamage
                )

                if (knocked) {
                    pushKillFeed("${shooter.name} [${shot.weapon.name}] → ${victim.name}")
                }
                shot.shooterId to rawHit.copy(damageDealt = finalDamage, victimKnocked = knocked)
            } else {
                val miss = closestMiss ?: HitResult(missMeters = 99.0, radius = shot.weapon.rWeapon, distance = 0.0, hit = false)
                shot.shooterId to miss
            }
        }

        if (outcome != null) {
            sendToPlayer(outcome.first, NetPacket.HitResultPacket(outcome.first, outcome.second))
            broadcastSnapshot()
        }
    }

    private fun runCountdownAndBegin() {
        countdownJob?.cancel()
        countdownJob = scope.launch {
            stateMutex.withLock { phase = MatchPhase.COUNTDOWN }
            for (sec in 3 downTo 1) {
                broadcast(NetPacket.Countdown(secondsLeft = sec, go = false))
                delay(1000L)
            }
            stateMutex.withLock {
                phase = MatchPhase.IN_MATCH
                val host = players.values.firstOrNull()
                val cLat = host?.lat ?: 19.9975
                val cLng = host?.lng ?: 73.7898
                zoneState = ZoneState(
                    centreLat = cLat,
                    centreLng = cLng,
                    radiusM = config.initialZoneRadiusM,
                    nextRadiusM = config.initialZoneRadiusM * 0.6,
                    phase = 1,
                    secondsToShrink = 60,
                    isShrinking = false
                )
                if (config.lootEnabled) {
                    generateLootCratesLocked(cLat, cLng, config.initialZoneRadiusM)
                }
            }
            broadcast(NetPacket.Countdown(secondsLeft = 0, go = true))
            broadcastSnapshot()
        }
    }

    private fun startAuthoritativeLoop() {
        tickJob?.cancel()
        tickJob = scope.launch {
            while (isActive) {
                delay(500L)
                tickServerState()
            }
        }
    }

    private suspend fun tickServerState() {
        val now = System.currentTimeMillis()
        var needsBroadcast = false

        stateMutex.withLock {
            players.replaceAll { _, p ->
                if (p.reloadingUntilMs > 0L && now >= p.reloadingUntilMs) {
                    val w = WeaponCatalog.get(p.weaponId)
                    val needed = w.magSize - p.magAmmo
                    val transfer = min(needed, p.spareAmmo)
                    needsBroadcast = true
                    p.copy(
                        magAmmo = p.magAmmo + transfer,
                        spareAmmo = p.spareAmmo - transfer,
                        reloadingUntilMs = 0L
                    )
                } else p
            }

            if (phase != MatchPhase.IN_MATCH) return

            players.replaceAll { _, p ->
                var cur = p
                if (cur.status == LifeStatus.ALIVE && now < cur.abilityActiveUntilMs && cur.ability == AbilityType.MEDIC_AURA) {
                    cur = cur.copy(hp = min(cur.maxHp, cur.hp + 5))
                }
                if (cur.status == LifeStatus.KNOCKED && now - cur.knockedAtMs >= 30_000L) {
                    needsBroadcast = true
                    cur = cur.copy(status = LifeStatus.DEAD)
                }
                if (cur.status == LifeStatus.DEAD && config.mode == GameModeType.DEATHMATCH && cur.respawnAtMs > 0L && now >= cur.respawnAtMs) {
                    needsBroadcast = true
                    cur = cur.copy(status = LifeStatus.ALIVE, hp = cur.maxHp, armor = config.startingArmor, respawnAtMs = 0L)
                }
                if (cur.isBot) {
                    val nextBearing = if ((now / 4000L) % 2L == 0L) 90.0 else 270.0
                    val (nLat, nLng) = BallisticsMath.destinationPoint(cur.lat, cur.lng, nextBearing, 0.6)
                    cur = cur.copy(lat = nLat, lng = nLng, speedMps = 1.2f, bearingDeg = nextBearing.toFloat(), lastLocationMs = now)
                }
                cur
            }

            val z = zoneState
            if (config.mode == GameModeType.BATTLE_ROYALE && z != null) {
                val nextSec = (z.secondsToShrink - 1).coerceAtLeast(0)
                zoneState = if (nextSec == 0 && !z.isShrinking) {
                    z.copy(isShrinking = true, secondsToShrink = 45)
                } else if (nextSec == 0 && z.isShrinking) {
                    val nextPhase = (z.phase + 1).coerceAtMost(4)
                    z.copy(
                        radiusM = z.nextRadiusM,
                        nextRadiusM = z.nextRadiusM * 0.6,
                        phase = nextPhase,
                        isShrinking = false,
                        secondsToShrink = 60
                    )
                } else {
                    val stepRadius = if (z.isShrinking) max(z.nextRadiusM, z.radiusM - (z.radiusM - z.nextRadiusM) / 45.0) else z.radiusM
                    z.copy(radiusM = stepRadius, secondsToShrink = nextSec)
                }

                val zoneDmgPerTick = z.phase
                players.replaceAll { _, p ->
                    if (p.status == LifeStatus.ALIVE && p.lat != 0.0) {
                        val dist = BallisticsMath.haversineMeters(p.lat, p.lng, z.centreLat, z.centreLng)
                        if (dist > z.radiusM) {
                            val hpAfter = (p.hp - zoneDmgPerTick).coerceAtLeast(0)
                            p.copy(hp = hpAfter, status = if (hpAfter == 0) LifeStatus.KNOCKED else LifeStatus.ALIVE, knockedAtMs = if (hpAfter == 0) now else p.knockedAtMs)
                        } else p
                    } else p
                }
            }

            if (config.lootEnabled && lootItems.isNotEmpty()) {
                val iterator = lootItems.iterator()
                while (iterator.hasNext()) {
                    val item = iterator.next()
                    val claimer = players.values.firstOrNull { p ->
                        p.status == LifeStatus.ALIVE && !p.isBot &&
                            BallisticsMath.haversineMeters(p.lat, p.lng, item.lat, item.lng) <= 4.0
                    }
                    val key = "${item.id}:${claimer?.id}"
                    if (claimer != null) {
                        val start = lootProximityTimers.putIfAbsent(key, now) ?: now
                        if (now - start >= 2_000L) {
                            applyLootToPlayerLocked(claimer, item)
                            iterator.remove()
                            lootProximityTimers.remove(key)
                            needsBroadcast = true
                        }
                    }
                }
            }

            evaluateWinConditionsLocked()
        }

        if (needsBroadcast || phase == MatchPhase.IN_MATCH) {
            broadcastSnapshot()
        }
    }

    private fun applyLootToPlayerLocked(player: PlayerState, item: LootItem) {
        val updated = when (item.type) {
            LootType.MEDKIT -> player.copy(hp = min(player.maxHp, player.hp + 40))
            LootType.ARMOR_PLATE -> player.copy(armor = min(50, player.armor + 25))
            LootType.AMMO_PACK -> {
                val w = WeaponCatalog.get(player.weaponId)
                player.copy(spareAmmo = player.spareAmmo + w.magSize)
            }
            LootType.WEAPON_CRATE -> {
                val w = WeaponCatalog.get(item.weaponId ?: "M4A1")
                player.copy(weaponId = w.id, magAmmo = w.magSize, spareAmmo = w.magSize * w.spareMags)
            }
        }
        players[player.id] = updated
    }

    private fun evaluateWinConditionsLocked() {
        if (config.mode == GameModeType.TRAINING) return
        when (config.mode) {
            GameModeType.DEATHMATCH -> {
                val top = players.values.maxByOrNull { it.kills }
                if (top != null && top.kills >= config.scoreLimit) {
                    phase = MatchPhase.RESULT
                }
            }
            GameModeType.BATTLE_ROYALE -> {
                val alive = players.values.filter { it.status != LifeStatus.DEAD }
                if (players.size > 1 && alive.size <= 1) {
                    phase = MatchPhase.RESULT
                }
            }
            else -> {
                val alphaAlive = players.values.any { it.team == TeamId.ALPHA && it.status == LifeStatus.ALIVE }
                val bravoAlive = players.values.any { it.team == TeamId.BRAVO && it.status == LifeStatus.ALIVE }
                if (!alphaAlive || !bravoAlive) {
                    phase = MatchPhase.RESULT
                }
            }
        }
    }

    private fun spawnTrainingDummyLocked() {
        val host = players.values.firstOrNull() ?: return
        val (botLat, botLng) = BallisticsMath.destinationPoint(
            lat = if (host.lat == 0.0) 19.9975 else host.lat,
            lng = if (host.lng == 0.0) 73.7898 else host.lng,
            bearingDeg = host.azimuthDeg.toDouble(),
            distanceM = 15.0
        )
        players["bot_dummy"] = PlayerState(
            id = "bot_dummy",
            name = "Target Bot (15m)",
            team = TeamId.BRAVO,
            hp = 100,
            maxHp = 100,
            armor = 0,
            lat = botLat,
            lng = botLng,
            lastLocationMs = System.currentTimeMillis(),
            isBot = true
        )
    }

    private fun generateLootCratesLocked(cLat: Double, cLng: Double, radiusM: Double) {
        lootItems.clear()
        val types = LootType.entries
        val guns = listOf("AWM", "M4A1", "MP40", "M1887")
        repeat(12) { idx ->
            val angle = Random.nextDouble(0.0, 360.0)
            val dist = Random.nextDouble(5.0, radiusM * 0.85)
            val (lat, lng) = BallisticsMath.destinationPoint(cLat, cLng, angle, dist)
            val type = types[idx % types.size]
            lootItems.add(
                LootItem(
                    id = "loot_$idx",
                    lat = lat,
                    lng = lng,
                    type = type,
                    weaponId = if (type == LootType.WEAPON_CRATE) guns[idx % guns.size] else null
                )
            )
        }
    }

    private suspend fun onPlayerDisconnected(playerId: String) {
        stateMutex.withLock {
            val p = players[playerId] ?: return
            players[playerId] = p.copy(disconnectedAtMs = System.currentTimeMillis())
        }
        broadcastSnapshot()
    }

    private fun pushKillFeed(entry: String) {
        if (killFeed.size >= 5) killFeed.removeFirst()
        killFeed.addLast(entry)
    }

    private suspend fun GameStateSyncSnapshot(overridePhase: MatchPhase, banner: String? = null): NetPacket.GameStateSync {
        return stateMutex.withLock {
            NetPacket.GameStateSync(
                roomCode = roomCode,
                phase = overridePhase,
                config = config,
                players = players.values.toList(),
                zone = zoneState,
                loot = lootItems.toList(),
                killFeed = killFeed.toList(),
                winnerBanner = banner
            )
        }
    }

    private suspend fun broadcastSnapshot() {
        val packet = stateMutex.withLock {
            NetPacket.GameStateSync(
                roomCode = roomCode,
                phase = phase,
                config = config,
                players = players.values.toList(),
                zone = zoneState,
                loot = lootItems.toList(),
                killFeed = killFeed.toList()
            )
        }
        broadcast(packet)
    }

    private suspend fun sendToPlayer(playerId: String, packet: NetPacket) {
        sessions[playerId]?.sendPacket(packet)
    }

    private suspend fun broadcast(packet: NetPacket) {
        val raw = TagZoneJson.encodeToString(NetPacket.serializer(), packet)
        sessions.values.forEach { session ->
            runCatching { session.send(Frame.Text(raw)) }
        }
    }

    private suspend fun DefaultWebSocketServerSession.sendPacket(packet: NetPacket) {
        val raw = TagZoneJson.encodeToString(NetPacket.serializer(), packet)
        runCatching { send(Frame.Text(raw)) }
    }

    private fun sanitizeCode(raw: String): String =
        raw.trim().uppercase().filter { it.isLetterOrDigit() }.take(6)

    private fun generateRoomCode(): String = Random.nextInt(1000, 9999).toString()

    private data class ScheduledShot(
        val shooterId: String,
        val shooterLat: Double,
        val shooterLng: Double,
        val shooterAccM: Float,
        val fixedAzimuthDeg: Double,
        val adsActive: Boolean,
        val moving: Boolean,
        val weapon: WeaponSpec,
        val candidateIds: List<String>,
        val impactDelayMs: Long
    )
}

// ============================================================================
// 7. OKHTTP CLIENT (ZERO-IP AUTO-DISCOVERY) + SENSORS + GPS + HAPTICS/AUDIO
// ============================================================================

class TagZoneClientController(
    private val context: Context,
    private val scope: CoroutineScope
) : SensorEventListener {

    val playerId: String = UUID.randomUUID().toString().take(8)
    var playerName: String = "Kamlesh"

    private val _gameState = MutableStateFlow<NetPacket.GameStateSync?>(null)
    val gameState: StateFlow<NetPacket.GameStateSync?> = _gameState.asStateFlow()

    private val _joinStatus = MutableStateFlow<String>("")
    val joinStatus: StateFlow<String> = _joinStatus.asStateFlow()

    private val _lastHitResult = MutableStateFlow<HitResult?>(null)
    val lastHitResult: StateFlow<HitResult?> = _lastHitResult.asStateFlow()

    private val _lastCountdown = MutableStateFlow<NetPacket.Countdown?>(null)
    val lastCountdown: StateFlow<NetPacket.Countdown?> = _lastCountdown.asStateFlow()

    private val _azimuthDeg = MutableStateFlow(0f)
    val azimuthDeg: StateFlow<Float> = _azimuthDeg.asStateFlow()

    private val _pitchDeg = MutableStateFlow(0f)
    val pitchDeg: StateFlow<Float> = _pitchDeg.asStateFlow()

    private val _adsActive = MutableStateFlow(false)
    val adsActive: StateFlow<Boolean> = _adsActive.asStateFlow()

    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(1800, TimeUnit.MILLISECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private var localServer: AuthoritativeGameServer? = null
    private var connectJob: Job? = null

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val fusedLocation: FusedLocationProviderClient = LocationServices.getFusedLocationProviderClient(context)
    private var locationCallback: LocationCallback? = null

    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private var filteredAzimuth = 0f
    private var steadySinceMs = 0L
    private var lastFlickReloadMs = 0L
    private var lastLat = 19.9975
    private var lastLng = 73.7898

    private val toneGen = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 85) }.getOrNull()

    fun getLocalIpAddress(): String = RoomDiscoveryManager.getPrimaryLocalIp()

    fun hostRoom(port: Int = 8765, customCode: String = ""): String {
        val srv = localServer ?: AuthoritativeGameServer(scope).also { localServer = it }
        srv.startServer(port, customCode)
        val code = srv.getRoomCode()
        connectToHost("127.0.0.1", port, code)
        return code
    }

    /**
     * Zero-IP Join: Automatically finds host via UDP beacon OR parallel subnet/hotspot gateway probe.
     */
    fun joinByCodeOnly(rawCode: String, fallbackHostIp: String = "", port: Int = 8765) {
        val cleanCode = rawCode.trim().uppercase().filter { it.isLetterOrDigit() }
        if (cleanCode.isEmpty()) {
            _joinStatus.value = "ERROR:Enter valid room code"
            return
        }

        connectJob?.cancel()
        webSocket?.close(1000, "New join attempt")
        _joinStatus.value = "SEARCHING:Finding room $cleanCode..."

        connectJob = scope.launch(Dispatchers.IO) {
            val connected = AtomicBoolean(false)

            // Build candidate IPs: UDP beacon discovery + local subnet gateway + standard Android/Windows hotspot IPs
            val udpJob = async {
                RoomDiscoveryManager.discoverHostIpByCode(context, cleanCode, 2500L)
            }

            val myIps = RoomDiscoveryManager.getAllLocalIpv4s()
            val candidateIps = buildSet {
                if (fallbackHostIp.isNotBlank() && fallbackHostIp != "127.0.0.1") add(fallbackHostIp.trim())
                myIps.forEach { ip ->
                    if (ip.contains(".")) {
                        val prefix = ip.substringBeforeLast(".")
                        add("$prefix.1")
                        // Also probe first 15 IPs on same Wi-Fi router subnet in case another phone hosted on router
                        for (hostOctet in 2..15) {
                            val cand = "$prefix.$hostOctet"
                            if (cand != ip) add(cand)
                        }
                    }
                }
                add("192.168.43.1")   // Android Hotspot default
                add("192.168.137.1")  // Windows Hotspot default
                add("192.168.187.1")  // Samsung/MIUI Hotspot alt
                add("192.168.1.1")
                add("192.168.0.1")
            }.toList()

            // Launch parallel probes on known gateways immediately while UDP listens
            val probeJobs = candidateIps.map { ip ->
                launch {
                    if (!connected.get()) {
                        trySingleSocketConnect(ip, port, cleanCode, connected)
                    }
                }
            }

            val discoveredIp = udpJob.await()
            if (discoveredIp != null && !connected.get()) {
                trySingleSocketConnect(discoveredIp, port, cleanCode, connected)
            }

            // Wait up to 4.5s for any probe to succeed
            val deadline = System.currentTimeMillis() + 4500L
            while (!connected.get() && System.currentTimeMillis() < deadline && isActive) {
                delay(150L)
            }

            probeJobs.forEach { it.cancel() }

            if (!connected.get() && _joinStatus.value.startsWith("SEARCHING")) {
                _joinStatus.value = "ERROR:Room $cleanCode not found. Connect to Host Wi-Fi/Hotspot"
            }
        }
    }

    private fun trySingleSocketConnect(ip: String, port: Int, cleanCode: String, connected: AtomicBoolean) {
        if (connected.get()) return
        val req = Request.Builder().url("ws://$ip:$port/tagzone").build()
        okHttp.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                if (connected.get()) {
                    ws.close(1000, "Already connected")
                    return
                }
                val joinPkt = NetPacket.JoinRoom(roomCode = cleanCode, playerId = playerId, name = playerName)
                ws.send(TagZoneJson.encodeToString(NetPacket.serializer(), joinPkt))
            }

            override fun onMessage(ws: WebSocket, text: String) {
                val packet = runCatching {
                    TagZoneJson.decodeFromString(NetPacket.serializer(), text)
                }.getOrNull() ?: return

                when (packet) {
                    is NetPacket.JoinAck -> {
                        if (packet.accepted && connected.compareAndSet(false, true)) {
                            webSocket = ws
                            _joinStatus.value = "CONNECTED:${packet.roomCode}"
                            sendPacket(
                                NetPacket.LocationUpdate(
                                    playerId = playerId,
                                    lat = lastLat,
                                    lng = lastLng,
                                    accuracyM = 5f,
                                    azimuth = _azimuthDeg.value
                                )
                            )
                        } else if (!packet.accepted) {
                            _joinStatus.value = "ERROR:${packet.reason}"
                            ws.close(1000, packet.reason)
                        }
                    }
                    is NetPacket.GameStateSync -> {
                        if (connected.get()) _gameState.value = packet
                    }
                    is NetPacket.HitResultPacket -> {
                        if (connected.get()) {
                            _lastHitResult.value = packet.result
                            playCue(if (packet.result.hit) AudioHapticCue.HIT_CONFIRM else AudioHapticCue.SHOT_AK47)
                        }
                    }
                    is NetPacket.Countdown -> {
                        if (connected.get()) {
                            _lastCountdown.value = packet
                            playCue(AudioHapticCue.COUNTDOWN_BEEP)
                        }
                    }
                    else -> Unit
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                // Ignore individual failed probes
            }
        })
    }

    fun connectToHost(hostIp: String, port: Int = 8765, roomCode: String) {
        webSocket?.close(1000, "Reconnecting")
        val req = Request.Builder().url("ws://$hostIp:$port/tagzone").build()
        webSocket = okHttp.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                sendPacket(NetPacket.JoinRoom(roomCode = roomCode, playerId = playerId, name = playerName))
                sendPacket(
                    NetPacket.LocationUpdate(
                        playerId = playerId,
                        lat = lastLat,
                        lng = lastLng,
                        accuracyM = 5f,
                        azimuth = _azimuthDeg.value
                    )
                )
            }

            override fun onMessage(ws: WebSocket, text: String) {
                val packet = runCatching {
                    TagZoneJson.decodeFromString(NetPacket.serializer(), text)
                }.getOrNull() ?: return

                when (packet) {
                    is NetPacket.JoinAck -> {
                        if (packet.accepted) {
                            _joinStatus.value = "CONNECTED:${packet.roomCode}"
                        } else {
                            _joinStatus.value = "ERROR:${packet.reason}"
                        }
                    }
                    is NetPacket.GameStateSync -> _gameState.value = packet
                    is NetPacket.HitResultPacket -> {
                        _lastHitResult.value = packet.result
                        playCue(if (packet.result.hit) AudioHapticCue.HIT_CONFIRM else AudioHapticCue.SHOT_AK47)
                    }
                    is NetPacket.Countdown -> {
                        _lastCountdown.value = packet
                        playCue(AudioHapticCue.COUNTDOWN_BEEP)
                    }
                    else -> Unit
                }
            }
        })
    }

    fun sendPacket(packet: NetPacket) {
        val raw = TagZoneJson.encodeToString(NetPacket.serializer(), packet)
        webSocket?.send(raw)
    }

    fun fire() {
        val me = _gameState.value?.players?.firstOrNull { it.id == playerId }
        val moving = (me?.speedMps ?: 0f) > 1.0f
        playCue(AudioHapticCue.SHOT_AK47)
        sendPacket(
            NetPacket.FireEvent(
                playerId = playerId,
                azimuth = _azimuthDeg.value,
                adsActive = _adsActive.value,
                moving = moving,
                weaponId = me?.weaponId ?: "AK-47"
            )
        )
    }

    fun reload() {
        val me = _gameState.value?.players?.firstOrNull { it.id == playerId }
        playCue(AudioHapticCue.MAG_RELOAD)
        sendPacket(NetPacket.ReloadRequest(playerId = playerId, weaponId = me?.weaponId ?: "AK-47"))
    }

    fun activateAbility() {
        playCue(AudioHapticCue.ABILITY_ACTIVE)
        sendPacket(NetPacket.UseAbility(playerId = playerId))
    }

    fun sendPingMarker() {
        sendPacket(NetPacket.PingMarker(playerId = playerId, lat = lastLat, lng = lastLng))
    }

    fun setManualAds(active: Boolean) {
        _adsActive.value = active
    }

    fun setManualAzimuth(deg: Float) {
        filteredAzimuth = ((deg % 360f) + 360f) % 360f
        _azimuthDeg.value = filteredAzimuth
    }

    fun startSensorsAndGps() {
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        startLocationUpdates()
    }

    fun stopSensorsAndGps() {
        sensorManager.unregisterListener(this)
        locationCallback?.let { fusedLocation.removeLocationUpdates(it) }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 500L)
            .setMinUpdateIntervalMillis(500L)
            .build()

        val cb = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val loc: Location = result.lastLocation ?: return
                lastLat = loc.latitude
                lastLng = loc.longitude
                val isMock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    loc.isMock
                } else {
                    @Suppress("DEPRECATION")
                    loc.isFromMockProvider
                }
                sendPacket(
                    NetPacket.LocationUpdate(
                        playerId = playerId,
                        lat = loc.latitude,
                        lng = loc.longitude,
                        accuracyM = loc.accuracy,
                        speed = loc.speed,
                        bearing = loc.bearing,
                        azimuth = _azimuthDeg.value,
                        isMock = isMock
                    )
                )
            }
        }
        locationCallback = cb
        fusedLocation.requestLocationUpdates(request, cb, Looper.getMainLooper())
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                SensorManager.getOrientation(rotationMatrix, orientationAngles)
                val rawAzimuth = ((Math.toDegrees(orientationAngles[0].toDouble()) + 360.0) % 360.0).toFloat()
                val diff = ((rawAzimuth - filteredAzimuth + 540f) % 360f) - 180f
                filteredAzimuth = (filteredAzimuth + 0.22f * diff + 360f) % 360f
                _azimuthDeg.value = filteredAzimuth

                val pitch = (-Math.toDegrees(orientationAngles[1].toDouble())).toFloat()
                _pitchDeg.value = pitch
            }

            Sensor.TYPE_GYROSCOPE -> {
                val mag = sqrt(
                    event.values[0] * event.values[0] +
                        event.values[1] * event.values[1] +
                        event.values[2] * event.values[2]
                )
                val now = System.currentTimeMillis()
                val levelHold = _pitchDeg.value in -15f..15f
                if (levelHold && mag < 0.3f) {
                    if (steadySinceMs == 0L) steadySinceMs = now
                    if (now - steadySinceMs >= 400L && !_adsActive.value) {
                        _adsActive.value = true
                        vibrateMs(25L)
                    }
                } else {
                    steadySinceMs = 0L
                    _adsActive.value = false
                }
            }

            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val now = System.currentTimeMillis()
                if (event.values[2] < -11.5f && now - lastFlickReloadMs >= 1500L) {
                    lastFlickReloadMs = now
                    reload()
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    fun playCue(cue: AudioHapticCue) {
        when (cue) {
            AudioHapticCue.HIT_CONFIRM -> {
                toneGen?.startTone(ToneGenerator.TONE_PROP_ACK, 90)
                vibrateMs(65L)
            }
            AudioHapticCue.MAG_RELOAD -> {
                toneGen?.startTone(ToneGenerator.TONE_PROP_BEEP2, 110)
                vibrateMs(40L)
            }
            AudioHapticCue.COUNTDOWN_BEEP -> {
                toneGen?.startTone(ToneGenerator.TONE_CDMA_PIP, 80)
                vibrateMs(30L)
            }
            else -> {
                toneGen?.startTone(ToneGenerator.TONE_PROP_BEEP, 55)
                vibrateMs(35L)
            }
        }
    }

    private fun vibrateMs(ms: Long) {
        val effect = VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator?.vibrate(effect)
        } else {
            @Suppress("DEPRECATION")
            val vib = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            vib?.vibrate(effect)
        }
    }

    fun shutdown() {
        connectJob?.cancel()
        stopSensorsAndGps()
        webSocket?.close(1000, "Shutdown")
        localServer?.stopServer()
        toneGen?.release()
    }
}

// ============================================================================
// 8. WEBVIEW JAVASCRIPT BRIDGE (Full Two-Way Connection to HTML/JS UI)
// ============================================================================

class TagZoneJsBridge(
    private val controller: TagZoneClientController,
    private val webView: WebView
) {
    @JavascriptInterface
    fun getSelfPlayerId(): String = controller.playerId

    @JavascriptInterface
    fun setPlayerName(name: String) {
        controller.playerName = name.ifBlank { "Kamlesh" }
    }

    @JavascriptInterface
    fun hostMatch(playerName: String): String {
        controller.playerName = playerName.ifBlank { "Kamlesh" }
        val code = controller.hostRoom()
        return """{"roomCode":"$code","hostIp":"${controller.getLocalIpAddress()}","playerId":"${controller.playerId}"}"""
    }

    @JavascriptInterface
    fun hostMatchWithCustomCode(playerName: String, customCode: String): String {
        controller.playerName = playerName.ifBlank { "Kamlesh" }
        val code = controller.hostRoom(customCode = customCode)
        return """{"roomCode":"$code","hostIp":"${controller.getLocalIpAddress()}","playerId":"${controller.playerId}"}"""
    }

    @JavascriptInterface
    fun joinByCodeOnly(roomCode: String, playerName: String, optionalIp: String) {
        controller.playerName = playerName.ifBlank { "Kamlesh" }
        controller.joinByCodeOnly(roomCode, optionalIp)
    }

    @JavascriptInterface
    fun getJoinStatus(): String = controller.joinStatus.value

    @JavascriptInterface
    fun joinMatch(hostIp: String, roomCode: String, playerName: String) {
        controller.playerName = playerName.ifBlank { "Kamlesh" }
        controller.joinByCodeOnly(roomCode, hostIp)
    }

    @JavascriptInterface
    fun startTraining(playerName: String) {
        controller.playerName = playerName.ifBlank { "Kamlesh" }
        controller.hostRoom()
        val cfg = ModeConfig(mode = GameModeType.TRAINING)
        controller.sendPacket(NetPacket.StartMatch(cfg))
    }

    @JavascriptInterface
    fun selectModeAndConfig(modeName: String, difficulty: String, zoneRadiusM: Double, lootOn: Boolean, startHp: Int, customCode: String) {
        val mode = runCatching { GameModeType.valueOf(modeName) }.getOrDefault(GameModeType.DUEL_1V1)
        val diff = runCatching { DifficultyPreset.valueOf(difficulty) }.getOrDefault(DifficultyPreset.NORMAL)
        val cfg = ModeConfig(
            mode = mode,
            difficulty = diff,
            initialZoneRadiusM = zoneRadiusM,
            lootEnabled = lootOn,
            startingHp = startHp,
            customRoomCode = customCode
        )
        controller.sendPacket(NetPacket.UpdateConfig(cfg))
    }

    @JavascriptInterface
    fun swapTeam(targetPlayerId: String, teamName: String) {
        val team = runCatching { TeamId.valueOf(teamName) }.getOrDefault(TeamId.ALPHA)
        controller.sendPacket(NetPacket.SwapTeam(targetPlayerId, team))
    }

    @JavascriptInterface
    fun startMatch() {
        val currentCfg = controller.gameState.value?.config ?: ModeConfig()
        controller.sendPacket(NetPacket.StartMatch(currentCfg))
    }

    @JavascriptInterface
    fun fire() = controller.fire()

    @JavascriptInterface
    fun reload() = controller.reload()

    @JavascriptInterface
    fun activateAbility() = controller.activateAbility()

    @JavascriptInterface
    fun toggleAds(active: Boolean) = controller.setManualAds(active)

    @JavascriptInterface
    fun setAzimuth(deg: Float) = controller.setManualAzimuth(deg)

    @JavascriptInterface
    fun reviveTick(holding: Boolean) {
        controller.sendPacket(NetPacket.ReviveTick(controller.playerId, holding))
    }

    @JavascriptInterface
    fun selectLoadout(weaponId: String, abilityName: String) {
        val ab = runCatching { AbilityType.valueOf(abilityName) }.getOrDefault(AbilityType.MEDIC_AURA)
        controller.sendPacket(NetPacket.SelectLoadout(controller.playerId, weaponId, ab))
    }

    fun pushInitInfo() {
        val json = """{"playerId":"${controller.playerId}","localIp":"${controller.getLocalIpAddress()}"}"""
        val escaped = json.replace("'", "\\'")
        webView.post {
            webView.evaluateJavascript("window.onNativeInit && window.onNativeInit('$escaped');", null)
        }
    }

    fun pushStateToWebView() {
        val state = controller.gameState.value ?: return
        val json = TagZoneJson.encodeToString(NetPacket.GameStateSync.serializer(), state)
        val escaped = json.replace("\\", "\\\\").replace("'", "\\'")
        webView.post {
            webView.evaluateJavascript("window.onNativeGameState && window.onNativeGameState('$escaped');", null)
        }
    }

    fun pushHitResult(hit: HitResult) {
        val json = TagZoneJson.encodeToString(HitResult.serializer(), hit)
        val escaped = json.replace("\\", "\\\\").replace("'", "\\'")
        webView.post {
            webView.evaluateJavascript("window.onNativeHitResult && window.onNativeHitResult('$escaped');", null)
        }
    }

    fun pushSensorTelemetry(azimuth: Float, pitch: Float, ads: Boolean) {
        val json = """{"azimuth":$azimuth,"pitch":$pitch,"ads":$ads}"""
        webView.post {
            webView.evaluateJavascript("window.onNativeTelemetry && window.onNativeTelemetry('$json');", null)
        }
    }
}
