package com.tacticalbr.game

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

val TagZoneJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

enum class GameModeType {
    DUEL_1V1, SQUAD_2V2, ELIMINATION, DEATHMATCH, BATTLE_ROYALE, CUSTOM, TRAINING
}

enum class DifficultyPreset(val multiplier: Double) {
    EASY(1.8), NORMAL(1.25), HARD(0.75)
}

enum class TeamId { ALPHA, BRAVO, SOLO }

enum class AbilityType { MEDIC_AURA, KINETIC_SHIELD, EMP_JAMMER, RADAR_PULSE }

enum class PlayerStatus { ALIVE, KNOCKED, DEAD }

enum class MatchPhase { LOBBY, COUNTDOWN, IN_MATCH, RESULT }

@Serializable
data class WeaponSpec(
    val id: String,
    val damage: Int,
    val magSize: Int,
    val spareAmmo: Int,
    val rangeM: Double,
    val baseHitRadiusM: Double,
    val bulletSpeedMps: Double,
    val reloadMs: Long
)

val WEAPON_CATALOG = mapOf(
    "AK-47" to WeaponSpec("AK-47", 25, 30, 120, 65.0, 5.5, 90.0, 900L),
    "AWM"   to WeaponSpec("AWM",   90, 5,  20,  120.0, 4.0, 160.0, 1300L),
    "M4A1"  to WeaponSpec("M4A1",  22, 30, 120, 70.0, 5.5, 95.0, 850L),
    "MP40"  to WeaponSpec("MP40",  18, 32, 128, 45.0, 6.5, 80.0, 750L),
    "M1887" to WeaponSpec("M1887", 85, 2,  16,  25.0, 8.5, 65.0, 1000L)
)

@Serializable
data class ModeConfig(
    val mode: GameModeType = GameModeType.DUEL_1V1,
    val difficulty: DifficultyPreset = DifficultyPreset.NORMAL,
    val initialZoneRadiusM: Double = 120.0,
    val lootEnabled: Boolean = true,
    val startingHp: Int = 100,
    val customRoomCode: String = ""
)

@Serializable
data class PlayerState(
    val id: String,
    val name: String,
    val team: TeamId = TeamId.ALPHA,
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val accuracyM: Float = 4.0f,
    val azimuthDeg: Float = 0.0f,
    val hp: Int = 100,
    val armor: Int = 50,
    val kills: Int = 0,
    val damageDealt: Int = 0,
    val weaponId: String = "AK-47",
    val magAmmo: Int = 30,
    val spareAmmo: Int = 120,
    val ability: AbilityType = AbilityType.MEDIC_AURA,
    val status: PlayerStatus = PlayerStatus.ALIVE,
    val reloadingUntilMs: Long = 0L,
    val shieldUntilMs: Long = 0L
)

@Serializable
data class LootDrop(
    val id: String,
    val lat: Double,
    val lng: Double,
    val type: String
)

@Serializable
data class HitResult(
    val hit: Boolean,
    val killed: Boolean = false,
    val targetId: String = "",
    val targetName: String = "",
    val damageDealt: Int = 0,
    val distance: Double = 0.0,
    val missMeters: Double = 0.0,
    val radius: Double = 5.0
)

@Serializable
sealed class NetPacket {
    @Serializable
    data class JoinRequest(val playerId: String, val playerName: String, val roomCode: String) : NetPacket()

    @Serializable
    data class UpdateConfig(val config: ModeConfig) : NetPacket()

    @Serializable
    data class SwapTeam(val targetPlayerId: String, val team: TeamId) : NetPacket()

    @Serializable
    data class SelectLoadout(val playerId: String, val weaponId: String, val ability: AbilityType) : NetPacket()

    @Serializable
    data class StartMatch(val config: ModeConfig) : NetPacket()

    @Serializable
    data class Telemetry(
        val playerId: String,
        val lat: Double,
        val lng: Double,
        val accuracyM: Float,
        val azimuthDeg: Float
    ) : NetPacket()

    @Serializable
    data class FireShot(
        val shooterId: String,
        val azimuthDeg: Float,
        val ads: Boolean,
        val weaponId: String
    ) : NetPacket()

    @Serializable
    data class ReloadWeapon(val playerId: String) : NetPacket()

    @Serializable
    data class UseAbility(val playerId: String) : NetPacket()

    @Serializable
    data class ReviveTick(val targetId: String, val holding: Boolean) : NetPacket()

    @Serializable
    data class ShotOutcome(val shooterId: String, val result: HitResult) : NetPacket()

    @Serializable
    data class GameStateSync(
        val roomCode: String,
        val phase: MatchPhase,
        val config: ModeConfig,
        val players: List<PlayerState>,
        val loot: List<LootDrop> = emptyList(),
        val killFeed: List<String> = emptyList()
    ) : NetPacket()
}

class TagZoneController(private val context: Context) : SensorEventListener, LocationListener {
    companion object {
        const val TCP_PORT = 45678
        const val UDP_DISCOVERY_PORT = 45679
    }

    val playerId: String = UUID.randomUUID().toString().take(8)
    var playerName: String = "Player"

    val gameState = MutableStateFlow<NetPacket.GameStateSync?>(null)
    val joinStatus = MutableStateFlow("")

    var bridge: TagZoneWebBridge? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverJob: Job? = null
    private var clientJob: Job? = null
    private var discoveryBeaconJob: Job? = null

    private var isHost = false
    private var activeRoomCode = "4829"
    private var currentConfig = ModeConfig()
    private val serverPlayers = ConcurrentHashMap<String, PlayerState>()
    private val clientWriters = ConcurrentHashMap<String, java.io.PrintWriter>()
    private val killFeedList = mutableListOf<String>()

    private var clientWriter: java.io.PrintWriter? = null

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val toneGen = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }.getOrNull()

    private val rotMatrix = FloatArray(9)
    private var smoothedAzimuth = 0f
    private var currentPitch = 60f
    private var manualAds = false
    private var manualAzimuthOverride: Float? = null

    private var currentLat = 0.0
    private var currentLng = 0.0
    private var currentAcc = 3.5f

    fun startSensorsAndLocation() {
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            runCatching {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0.5f, this)
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 1.0f, this)
                locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { onLocationChanged(it) }
            }
        }
    }

    fun stopAll() {
        sensorManager.unregisterListener(this)
        runCatching { locationManager.removeUpdates(this) }
        serverJob?.cancel()
        clientJob?.cancel()
        discoveryBeaconJob?.cancel()
        runCatching { toneGen?.release() }
    }

    fun playGunHaptic(isHeavy: Boolean = false) {
        triggerHaptic(if (isHeavy) 80L else 40L)
    }

    fun playHitSound(killed: Boolean = false) {
        try {
            toneGen?.startTone(
                if (killed) ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD else ToneGenerator.TONE_PROP_ACK,
                if (killed) 220 else 110
            )
            triggerHaptic(if (killed) 120L else 65L)
        } catch (_: Exception) {}
    }

    private fun triggerHaptic(ms: Long) {
        try {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(ms)
            }
        } catch (_: Exception) {}
    }

    /**
     * Exact +Y Top-Edge Barrel Projection:
     * Column 1 of rotation matrix (rotMatrix[1] = East, rotMatrix[4] = North, rotMatrix[7] = Up)
     * represents the exact 3D direction of the phone's TOP EDGE (+Y axis) in world space!
     * Works accurately whether the phone is held flat (0°), tilted (45°), or upright (80°).
     */
    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)

            val topEdgeEast = rotMatrix[1].toDouble()
            val topEdgeNorth = rotMatrix[4].toDouble()
            val topEdgeUp = rotMatrix[7].toDouble()

            var rawDeg = Math.toDegrees(atan2(topEdgeEast, topEdgeNorth)).toFloat()
            if (rawDeg < 0f) rawDeg += 360f

            val diff = ((rawDeg - smoothedAzimuth + 540f) % 360f) - 180f
            smoothedAzimuth = (smoothedAzimuth + 0.32f * diff + 360f) % 360f

            val pitchDeg = Math.toDegrees(kotlin.math.asin(topEdgeUp.coerceIn(-1.0, 1.0))).toFloat()
            currentPitch = pitchDeg

            val effectiveAz = manualAzimuthOverride ?: smoothedAzimuth
            bridge?.pushSensorTelemetry(effectiveAz, currentPitch, manualAds)

            if (gameState.value?.phase == MatchPhase.IN_MATCH) {
                sendPacket(NetPacket.Telemetry(playerId, currentLat, currentLng, currentAcc, effectiveAz))
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onLocationChanged(location: Location) {
        currentLat = location.latitude
        currentLng = location.longitude
        currentAcc = max(2.0f, location.accuracy)
        val az = manualAzimuthOverride ?: smoothedAzimuth
        sendPacket(NetPacket.Telemetry(playerId, currentLat, currentLng, currentAcc, az))
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    fun setManualAds(active: Boolean) {
        manualAds = active
    }

    fun setManualAzimuth(deg: Float) {
        manualAzimuthOverride = ((deg % 360f) + 360f) % 360f
    }

    fun getLocalIpAddress(): String {
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            for (intf in interfaces) {
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress ?: "192.168.43.1"
                    }
                }
            }
        }
        return "192.168.43.1"
    }

    fun hostRoom(customCode: String = ""): String {
        stopNetwork()
        isHost = true
        activeRoomCode = customCode.trim().uppercase().takeIf { it.length >= 4 }
            ?: (1000..9999).random().toString()

        serverPlayers.clear()
        killFeedList.clear()
        currentConfig = currentConfig.copy(customRoomCode = activeRoomCode)

        serverPlayers[playerId] = PlayerState(
            id = playerId,
            name = playerName,
            team = TeamId.ALPHA,
            lat = currentLat,
            lng = currentLng,
            accuracyM = currentAcc,
            azimuthDeg = smoothedAzimuth,
            hp = currentConfig.startingHp
        )

        startTcpHostServer()
        startUdpDiscoveryResponder()
        broadcastHostState(MatchPhase.LOBBY)
        return activeRoomCode
    }

    private fun stopNetwork() {
        serverJob?.cancel()
        clientJob?.cancel()
        discoveryBeaconJob?.cancel()
        clientWriters.clear()
        clientWriter = null
    }

    private fun startTcpHostServer() {
        serverJob = scope.launch {
            runCatching {
                val server = ServerSocket(TCP_PORT)
                while (isActive) {
                    val socket = server.accept()
                    launch { handleHostClient(socket) }
                }
            }
        }
    }

    private suspend fun handleHostClient(socket: Socket) {
        var boundPlayerId: String? = null
        runCatching {
            val reader = socket.getInputStream().bufferedReader()
            val writer = java.io.PrintWriter(socket.getOutputStream(), true)
            while (true) {
                val line = reader.readLine() ?: break
                val pkt = TagZoneJson.decodeFromString(NetPacket.serializer(), line)
                if (pkt is NetPacket.JoinRequest) {
                    if (pkt.roomCode.equals(activeRoomCode, ignoreCase = true)) {
                        if (currentConfig.mode == GameModeType.DUEL_1V1 &&
                            serverPlayers.size >= 2 &&
                            !serverPlayers.containsKey(pkt.playerId)
                        ) {
                            continue
                        }
                        boundPlayerId = pkt.playerId
                        clientWriters[pkt.playerId] = writer
                        val alphaCount = serverPlayers.values.count { it.team == TeamId.ALPHA }
                        val bravoCount = serverPlayers.values.count { it.team == TeamId.BRAVO }
                        val assignedTeam = if (bravoCount < alphaCount) TeamId.BRAVO else TeamId.ALPHA

                        serverPlayers[pkt.playerId] = PlayerState(
                            id = pkt.playerId,
                            name = pkt.playerName,
                            team = assignedTeam,
                            hp = currentConfig.startingHp
                        )
                        broadcastHostState(gameState.value?.phase ?: MatchPhase.LOBBY)
                    }
                } else {
                    processHostPacket(pkt)
                }
            }
        }
        boundPlayerId?.let {
            clientWriters.remove(it)
            serverPlayers.remove(it)
            broadcastHostState(gameState.value?.phase ?: MatchPhase.LOBBY)
        }
        runCatching { socket.close() }
    }

    private fun startUdpDiscoveryResponder() {
        discoveryBeaconJob = scope.launch {
            runCatching {
                val socket = DatagramSocket(UDP_DISCOVERY_PORT)
                socket.broadcast = true
                val buf = ByteArray(512)
                while (isActive) {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val msg = String(packet.data, 0, packet.length).trim()
                    if (msg.startsWith("TAGZONE_DISCOVER:")) {
                        val requestedCode = msg.substringAfter("TAGZONE_DISCOVER:").trim()
                        if (requestedCode.equals(activeRoomCode, ignoreCase = true)) {
                            val reply = "TAGZONE_HERE:$activeRoomCode:${getLocalIpAddress()}".toByteArray()
                            val resp = DatagramPacket(reply, reply.size, packet.address, packet.port)
                            socket.send(resp)
                        }
                    }
                }
            }
        }
    }

    fun joinByCodeOnly(roomCode: String, optionalIp: String = "") {
        stopNetwork()
        isHost = false
        val code = roomCode.trim().uppercase()
        activeRoomCode = code
        joinStatus.value = "SEARCHING:Broadcasting for room $code..."

        clientJob = scope.launch {
            var resolvedIp = optionalIp.trim()
            if (resolvedIp.isEmpty()) {
                resolvedIp = discoverHostIpByCode(code) ?: ""
            }
            if (resolvedIp.isEmpty()) {
                joinStatus.value = "ERROR:Room $code not found on same Wi-Fi/Hotspot"
                return@launch
            }
            joinStatus.value = "SEARCHING:Connecting to $resolvedIp..."
            connectTcpClient(resolvedIp, code)
        }
    }

    private fun discoverHostIpByCode(code: String): String? {
        runCatching {
            val socket = DatagramSocket()
            socket.broadcast = true
            socket.soTimeout = 700
            val query = "TAGZONE_DISCOVER:$code".toByteArray()

            val targets = mutableListOf(InetAddress.getByName("255.255.255.255"), InetAddress.getByName("192.168.43.1"))
            val localIp = getLocalIpAddress()
            val prefix = localIp.substringBeforeLast(".", "")
            if (prefix.isNotEmpty()) {
                targets.add(InetAddress.getByName("$prefix.255"))
            }

            repeat(5) {
                for (addr in targets) {
                    runCatching {
                        socket.send(DatagramPacket(query, query.size, addr, UDP_DISCOVERY_PORT))
                    }
                }
                val buf = ByteArray(512)
                val resp = DatagramPacket(buf, buf.size)
                runCatching {
                    socket.receive(resp)
                    val text = String(resp.data, 0, resp.length).trim()
                    if (text.startsWith("TAGZONE_HERE:$code:")) {
                        socket.close()
                        return resp.address.hostAddress
                    }
                }
            }
            socket.close()
        }
        return null
    }

    private suspend fun connectTcpClient(hostIp: String, code: String) {
        runCatching {
            val socket = Socket(hostIp, TCP_PORT)
            val writer = java.io.PrintWriter(socket.getOutputStream(), true)
            val reader = socket.getInputStream().bufferedReader()
            clientWriter = writer

            val joinPkt = NetPacket.JoinRequest(playerId, playerName, code)
            writer.println(TagZoneJson.encodeToString(NetPacket.serializer(), joinPkt))
            joinStatus.value = "CONNECTED:$hostIp"

            while (true) {
                val line = reader.readLine() ?: break
                val pkt = TagZoneJson.decodeFromString(NetPacket.serializer(), line)
                when (pkt) {
                    is NetPacket.GameStateSync -> {
                        gameState.value = pkt
                        bridge?.pushStateToWebView()
                    }
                    is NetPacket.ShotOutcome -> {
                        if (pkt.shooterId == playerId) {
                            if (pkt.result.hit) playHitSound(pkt.result.killed)
                            bridge?.pushHitResult(pkt.result)
                        }
                    }
                    else -> {}
                }
            }
        }.onFailure {
            joinStatus.value = "ERROR:Connection failed (${it.message ?: "timeout"})"
        }
    }

    fun fire() {
        val w = WEAPON_CATALOG[gameState.value?.players?.find { it.id == playerId }?.weaponId ?: "AK-47"]
            ?: WEAPON_CATALOG["AK-47"]!!
        playGunHaptic(w.id == "AWM" || w.id == "M1887")
        val az = manualAzimuthOverride ?: smoothedAzimuth
        sendPacket(NetPacket.FireShot(playerId, az, manualAds, w.id))
    }

    fun reload() {
        sendPacket(NetPacket.ReloadWeapon(playerId))
    }

    fun activateAbility() {
        sendPacket(NetPacket.UseAbility(playerId))
    }

    fun sendPacket(pkt: NetPacket) {
        if (isHost) {
            processHostPacket(pkt)
        } else {
            scope.launch {
                runCatching {
                    clientWriter?.println(TagZoneJson.encodeToString(NetPacket.serializer(), pkt))
                }
            }
        }
    }

    private fun processHostPacket(pkt: NetPacket) {
        when (pkt) {
            is NetPacket.UpdateConfig -> {
                currentConfig = pkt.config
                if (pkt.config.customRoomCode.trim().length >= 4) {
                    activeRoomCode = pkt.config.customRoomCode.trim().uppercase()
                }
                serverPlayers.replaceAll { _, p -> p.copy(hp = currentConfig.startingHp) }
                broadcastHostState(gameState.value?.phase ?: MatchPhase.LOBBY)
            }

            is NetPacket.SwapTeam -> {
                serverPlayers[pkt.targetPlayerId]?.let {
                    serverPlayers[pkt.targetPlayerId] = it.copy(team = pkt.team)
                    broadcastHostState(gameState.value?.phase ?: MatchPhase.LOBBY)
                }
            }

            is NetPacket.SelectLoadout -> {
                val w = WEAPON_CATALOG[pkt.weaponId] ?: WEAPON_CATALOG["AK-47"]!!
                serverPlayers[pkt.playerId]?.let {
                    serverPlayers[pkt.playerId] = it.copy(
                        weaponId = w.id,
                        magAmmo = w.magSize,
                        spareAmmo = w.spareAmmo,
                        ability = pkt.ability
                    )
                    broadcastHostState(gameState.value?.phase ?: MatchPhase.LOBBY)
                }
            }

            is NetPacket.StartMatch -> {
                currentConfig = pkt.config
                serverPlayers.replaceAll { _, p ->
                    val w = WEAPON_CATALOG[p.weaponId] ?: WEAPON_CATALOG["AK-47"]!!
                    p.copy(
                        hp = currentConfig.startingHp,
                        armor = 50,
                        kills = 0,
                        damageDealt = 0,
                        magAmmo = w.magSize,
                        spareAmmo = w.spareAmmo,
                        status = PlayerStatus.ALIVE
                    )
                }
                if (pkt.config.mode == GameModeType.TRAINING) {
                    serverPlayers["bot-1"] = PlayerState(
                        id = "bot-1",
                        name = "TARGET BOT",
                        team = TeamId.BRAVO,
                        lat = if (currentLat != 0.0) currentLat + 0.00012 else 0.0,
                        lng = if (currentLng != 0.0) currentLng + 0.00004 else 0.0,
                        azimuthDeg = 180f,
                        hp = 100,
                        armor = 25
                    )
                    broadcastHostState(MatchPhase.IN_MATCH)
                } else {
                    broadcastHostState(MatchPhase.COUNTDOWN)
                    scope.launch {
                        delay(2200)
                        broadcastHostState(MatchPhase.IN_MATCH)
                    }
                }
            }

            is NetPacket.Telemetry -> {
                serverPlayers[pkt.playerId]?.let {
                    serverPlayers[pkt.playerId] = it.copy(
                        lat = pkt.lat,
                        lng = pkt.lng,
                        accuracyM = pkt.accuracyM,
                        azimuthDeg = pkt.azimuthDeg
                    )
                    broadcastHostState(gameState.value?.phase ?: MatchPhase.IN_MATCH)
                }
            }

            is NetPacket.FireShot -> {
                val shooter = serverPlayers[pkt.shooterId] ?: return
                if (shooter.status != PlayerStatus.ALIVE || shooter.magAmmo <= 0) return
                val weapon = WEAPON_CATALOG[pkt.weaponId] ?: WEAPON_CATALOG["AK-47"]!!
                serverPlayers[pkt.shooterId] = shooter.copy(magAmmo = shooter.magAmmo - 1)

                val enemies = serverPlayers.values.filter {
                    it.id != shooter.id && it.team != shooter.team && it.status == PlayerStatus.ALIVE
                }

                var bestTarget: PlayerState? = null
                var bestOutcome: HitResult? = null
                var bestRatio = Double.MAX_VALUE

                for (enemy in enemies) {
                    val outcome = evaluateVirtualCircleHit(shooter, enemy, pkt.azimuthDeg, pkt.ads, weapon)
                    if (outcome.hit) {
                        val ratio = outcome.missMeters / max(0.1, outcome.radius)
                        if (ratio < bestRatio) {
                            bestRatio = ratio
                            bestTarget = enemy
                            bestOutcome = outcome
                        }
                    } else if (bestOutcome == null) {
                        bestOutcome = outcome
                    }
                }

                if (bestTarget != null && bestOutcome != null) {
                    var remDmg = weapon.damage
                    var newArmor = bestTarget.armor
                    var newHp = bestTarget.hp

                    if (newArmor > 0) {
                        val absorbed = min(newArmor, remDmg)
                        newArmor -= absorbed
                        remDmg -= absorbed
                    }
                    newHp = max(0, newHp - remDmg)

                    val isEliminated = newHp == 0
                    val newStatus = if (isEliminated) {
                        if (currentConfig.mode == GameModeType.DUEL_1V1 || currentConfig.mode == GameModeType.TRAINING) {
                            PlayerStatus.DEAD
                        } else {
                            PlayerStatus.KNOCKED
                        }
                    } else {
                        PlayerStatus.ALIVE
                    }

                    serverPlayers[bestTarget.id] = bestTarget.copy(
                        hp = newHp,
                        armor = newArmor,
                        status = newStatus
                    )

                    val updatedShooter = serverPlayers[shooter.id]!!
                    serverPlayers[shooter.id] = updatedShooter.copy(
                        kills = updatedShooter.kills + if (isEliminated) 1 else 0,
                        damageDealt = updatedShooter.damageDealt + weapon.damage
                    )

                    killFeedList.add(
                        if (isEliminated) "${shooter.name} ELIMINATED ${bestTarget.name}!"
                        else "${shooter.name} [${weapon.id}] -> ${bestTarget.name} (-${weapon.damage})"
                    )
                    if (killFeedList.size > 6) killFeedList.removeAt(0)

                    val finalResult = bestOutcome.copy(
                        hit = true,
                        killed = isEliminated,
                        targetId = bestTarget.id,
                        targetName = bestTarget.name,
                        damageDealt = weapon.damage
                    )
                    dispatchShotOutcome(shooter.id, finalResult)

                    val aliveBravo = serverPlayers.values.count { it.team == TeamId.BRAVO && it.status == PlayerStatus.ALIVE }
                    val aliveAlpha = serverPlayers.values.count { it.team == TeamId.ALPHA && it.status == PlayerStatus.ALIVE }
                    if (serverPlayers.size >= 2 && (aliveBravo == 0 || aliveAlpha == 0)) {
                        broadcastHostState(MatchPhase.RESULT)
                        return
                    }
                } else {
                    val missRes = bestOutcome ?: HitResult(hit = false)
                    dispatchShotOutcome(shooter.id, missRes)
                }

                broadcastHostState(gameState.value?.phase ?: MatchPhase.IN_MATCH)
            }

            is NetPacket.ReloadWeapon -> {
                val p = serverPlayers[pkt.playerId] ?: return
                val w = WEAPON_CATALOG[p.weaponId] ?: WEAPON_CATALOG["AK-47"]!!
                val needed = w.magSize - p.magAmmo
                val transfer = min(needed, p.spareAmmo)
                if (transfer > 0) {
                    serverPlayers[pkt.playerId] = p.copy(
                        magAmmo = p.magAmmo + transfer,
                        spareAmmo = p.spareAmmo - transfer
                    )
                    broadcastHostState(gameState.value?.phase ?: MatchPhase.IN_MATCH)
                }
            }

            is NetPacket.UseAbility -> {
                val p = serverPlayers[pkt.playerId] ?: return
                if (p.ability == AbilityType.MEDIC_AURA) {
                    serverPlayers[pkt.playerId] = p.copy(hp = min(currentConfig.startingHp, p.hp + 40))
                } else if (p.ability == AbilityType.KINETIC_SHIELD) {
                    serverPlayers[pkt.playerId] = p.copy(armor = min(50, p.armor + 35))
                }
                broadcastHostState(gameState.value?.phase ?: MatchPhase.IN_MATCH)
            }

            else -> {}
        }
    }

    /**
     * 360° Virtual Hit-Circle Ballistics:
     * - Har mobile ke charo aur Virtual Hit Circle (radius R) define hota hai.
     * - Jab shooter apna +Y top edge opponent ki direction me point karke fire karta hai,
     *   chahe aamne-saamne close-range (< 6m) ho ya outdoor GPS distance par,
     *   agar ray Virtual Hit Circle ke andar aati hai toh 100% hit & damage lagta hai!
     */
    private fun evaluateVirtualCircleHit(
        shooter: PlayerState,
        target: PlayerState,
        shotAzimuthDeg: Float,
        ads: Boolean,
        weapon: WeaponSpec
    ): HitResult {
        val stanceFactor = if (ads) 0.8 else 1.0
        val virtualRadius = max(
            3.5,
            min(15.0, weapon.baseHitRadiusM * currentConfig.difficulty.multiplier * stanceFactor + 0.35 * (shooter.accuracyM + target.accuracyM))
        )
        val maxRange = if (ads) weapon.rangeM * 1.2 else weapon.rangeM

        val hasGps = shooter.lat != 0.0 && target.lat != 0.0
        var dx = 0.0
        var dy = 0.0
        var rawDist = 0.0

        if (hasGps) {
            val rEarth = 6371000.0
            val dLatRad = Math.PI / 180.0
            val cosLat = cos(shooter.lat * dLatRad)
            dx = (target.lng - shooter.lng) * dLatRad * rEarth * cosLat
            dy = (target.lat - shooter.lat) * dLatRad * rEarth
            rawDist = hypot(dx, dy)
        }

        // Close-range / Indoor (< 5m GPS distance or 0,0 indoor):
        // Two players standing face-to-face have opposite top-edge headings:
        // shooterAzimuth ≈ (targetAzimuth + 180°) % 360°
        if (!hasGps || rawDist < 5.0) {
            val expectedFaceToFaceAz = (target.azimuthDeg + 180f) % 360f
            val faceErr = abs(((expectedFaceToFaceAz - shotAzimuthDeg + 540f) % 360f) - 180f).toDouble()
            val effectiveDist = if (rawDist < 3.0) 4.0 else rawDist
            val missM = effectiveDist * sin(Math.toRadians(min(90.0, faceErr)))
            val isHit = faceErr <= 38.0
            return HitResult(
                hit = isHit,
                missMeters = missM,
                radius = virtualRadius,
                distance = effectiveDist
            )
        }

        // Outdoor GPS distance (>= 5m): check if shot azimuth intersects target's Virtual Hit Circle
        val targetBearing = ((Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0).toFloat()
        val angleErr = abs(((targetBearing - shotAzimuthDeg + 540f) % 360f) - 180f).toDouble()

        if (angleErr >= 90.0) {
            return HitResult(hit = false, missMeters = rawDist, radius = virtualRadius, distance = rawDist)
        }

        val perpMissMeters = rawDist * sin(Math.toRadians(angleErr))
        val isHit = rawDist <= maxRange && perpMissMeters <= virtualRadius

        return HitResult(
            hit = isHit,
            missMeters = perpMissMeters,
            radius = virtualRadius,
            distance = rawDist
        )
    }

    private fun dispatchShotOutcome(shooterId: String, result: HitResult) {
        if (shooterId == playerId) {
            if (result.hit) playHitSound(result.killed)
            bridge?.pushHitResult(result)
        } else {
            val pkt = NetPacket.ShotOutcome(shooterId, result)
            val line = TagZoneJson.encodeToString(NetPacket.serializer(), pkt)
            scope.launch {
                runCatching { clientWriters[shooterId]?.println(line) }
            }
        }
    }

    private fun broadcastHostState(phase: MatchPhase) {
        val sync = NetPacket.GameStateSync(
            roomCode = activeRoomCode,
            phase = phase,
            config = currentConfig,
            players = serverPlayers.values.toList(),
            killFeed = killFeedList.toList()
        )
        gameState.value = sync
        bridge?.pushStateToWebView()

        val encoded = TagZoneJson.encodeToString(NetPacket.serializer(), sync)
        scope.launch {
            clientWriters.values.forEach { writer ->
                runCatching { writer.println(encoded) }
            }
        }
    }
}

class TagZoneWebBridge(
    private val controller: TagZoneController,
    private val webView: WebView
) {
    @JavascriptInterface
    fun getSelfPlayerId(): String = controller.playerId

    @JavascriptInterface
    fun setPlayerName(name: String) {
        controller.playerName = name.trim().ifBlank { "Player" }
    }

    @JavascriptInterface
    fun hostMatch(playerName: String): String {
        controller.playerName = playerName.trim().ifBlank { "Player" }
        val code = controller.hostRoom()
        return """{"roomCode":"$code","hostIp":"${controller.getLocalIpAddress()}","playerId":"${controller.playerId}"}"""
    }

    @JavascriptInterface
    fun hostMatchWithCustomCode(playerName: String, customCode: String): String {
        controller.playerName = playerName.trim().ifBlank { "Player" }
        val code = controller.hostRoom(customCode = customCode)
        return """{"roomCode":"$code","hostIp":"${controller.getLocalIpAddress()}","playerId":"${controller.playerId}"}"""
    }

    @JavascriptInterface
    fun joinByCodeOnly(roomCode: String, playerName: String, optionalIp: String) {
        controller.playerName = playerName.trim().ifBlank { "Player" }
        controller.joinByCodeOnly(roomCode, optionalIp)
    }

    @JavascriptInterface
    fun getJoinStatus(): String = controller.joinStatus.value

    @JavascriptInterface
    fun joinMatch(hostIp: String, roomCode: String, playerName: String) {
        controller.playerName = playerName.trim().ifBlank { "Player" }
        controller.joinByCodeOnly(roomCode, hostIp)
    }

    @JavascriptInterface
    fun startTraining(playerName: String) {
        controller.playerName = playerName.trim().ifBlank { "Player" }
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
