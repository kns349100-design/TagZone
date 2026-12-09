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
import java.io.BufferedWriter
import java.io.OutputStreamWriter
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
import kotlin.math.asin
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
    EASY(1.65), NORMAL(1.15), HARD(0.75)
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
    "AK-47" to WeaponSpec("AK-47", 25, 30, 120, 70.0, 5.0, 95.0, 900L),
    "AWM"   to WeaponSpec("AWM",   90, 5,  20,  130.0, 3.8, 165.0, 1300L),
    "M4A1"  to WeaponSpec("M4A1",  22, 30, 120, 75.0, 5.2, 100.0, 850L),
    "MP40"  to WeaponSpec("MP40",  18, 32, 128, 45.0, 6.2, 85.0, 750L),
    "M1887" to WeaponSpec("M1887", 85, 2,  16,  25.0, 8.0, 70.0, 1000L)
)

@Serializable
data class ModeConfig(
    val mode: GameModeType = GameModeType.DUEL_1V1,
    val difficulty: DifficultyPreset = DifficultyPreset.NORMAL,
    val initialZoneRadiusM: Double = 100.0,
    val lootEnabled: Boolean = false,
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
    val accuracyM: Float = 3.5f,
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
        const val UDP_TELEMETRY_PORT = 45680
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
    private var udpTelemetryServerJob: Job? = null
    private var stateTickJob: Job? = null

    private var isHost = false
    private var activeRoomCode = "4829"
    private var currentConfig = ModeConfig(mode = GameModeType.DUEL_1V1)
    private var currentPhase = MatchPhase.LOBBY
    private var stateDirty = false

    private val serverPlayers = ConcurrentHashMap<String, PlayerState>()
    private val clientWriters = ConcurrentHashMap<String, BufferedWriter>()
    private val killFeedList = mutableListOf<String>()

    private var clientWriter: BufferedWriter? = null
    private var resolvedHostAddress: InetAddress? = null
    private val udpClientSocket = runCatching { DatagramSocket() }.getOrNull()

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val toneGen = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 100) }.getOrNull()

    private val rotMatrix = FloatArray(9)
    private var smoothedAzimuth = 0f
    private var currentPitch = 60f
    private var manualAds = false
    private var manualAzimuthOverride: Float? = null
    private var lastUiPushMs = 0L
    private var lastNetTelemetryMs = 0L

    private var currentLat = 0.0
    private var currentLng = 0.0
    private var currentAcc = 3.0f

    fun startSensorsAndLocation() {
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            runCatching {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 350L, 0.25f, this)
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 1.0f, this)
                locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { onLocationChanged(it) }
            }
        }
    }

    fun stopAll() {
        sensorManager.unregisterListener(this)
        runCatching { locationManager.removeUpdates(this) }
        stopNetwork()
        runCatching { udpClientSocket?.close() }
        runCatching { toneGen?.release() }
    }

    fun playGunSound(isHeavy: Boolean = false) {
        try {
            toneGen?.startTone(
                if (isHeavy) ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK else ToneGenerator.TONE_PROP_BEEP2,
                if (isHeavy) 150 else 85
            )
            triggerHaptic(if (isHeavy) 70L else 35L)
        } catch (_: Exception) {}
    }

    fun playHitSound() {
        try {
            toneGen?.startTone(ToneGenerator.TONE_PROP_ACK, 110)
            triggerHaptic(55L)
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

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)

            // Exact +Y top-edge direction in all 360° (works flat or upright)
            val topEast = rotMatrix[1].toDouble()
            val topNorth = rotMatrix[4].toDouble()
            val topUp = rotMatrix[7].toDouble()

            var rawDeg = Math.toDegrees(atan2(topEast, topNorth)).toFloat()
            if (rawDeg < 0f) rawDeg += 360f

            val diff = ((rawDeg - smoothedAzimuth + 540f) % 360f) - 180f
            smoothedAzimuth = (smoothedAzimuth + 0.35f * diff + 360f) % 360f
            currentPitch = Math.toDegrees(asin(topUp.coerceIn(-1.0, 1.0))).toFloat()

            val effectiveAz = manualAzimuthOverride ?: smoothedAzimuth
            val now = System.currentTimeMillis()

            // Smooth 20 FPS UI compass update without DOM rebuild
            if (now - lastUiPushMs >= 50L) {
                lastUiPushMs = now
                bridge?.pushSensorTelemetry(effectiveAz, currentPitch, manualAds)
            }

            // High-speed 15 Hz UDP telemetry during 1v1 match (zero TCP blocking)
            if (currentPhase == MatchPhase.IN_MATCH && now - lastNetTelemetryMs >= 65L) {
                lastNetTelemetryMs = now
                sendFastTelemetry(NetPacket.Telemetry(playerId, currentLat, currentLng, currentAcc, effectiveAz))
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onLocationChanged(location: Location) {
        currentLat = location.latitude
        currentLng = location.longitude
        currentAcc = max(2.0f, location.accuracy)
        val az = manualAzimuthOverride ?: smoothedAzimuth
        sendFastTelemetry(NetPacket.Telemetry(playerId, currentLat, currentLng, currentAcc, az))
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
        currentPhase = MatchPhase.LOBBY
        activeRoomCode = customCode.trim().uppercase().takeIf { it.length >= 4 }
            ?: (1000..9999).random().toString()

        serverPlayers.clear()
        killFeedList.clear()
        currentConfig = currentConfig.copy(mode = GameModeType.DUEL_1V1, customRoomCode = activeRoomCode)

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
        startUdpTelemetryReceiver()
        startHostStateLoop()
        broadcastHostStateNow(MatchPhase.LOBBY)
        return activeRoomCode
    }

    private fun stopNetwork() {
        serverJob?.cancel()
        clientJob?.cancel()
        discoveryBeaconJob?.cancel()
        udpTelemetryServerJob?.cancel()
        stateTickJob?.cancel()
        clientWriters.clear()
        clientWriter = null
        resolvedHostAddress = null
    }

    private fun startHostStateLoop() {
        stateTickJob = scope.launch {
            while (isActive) {
                delay(50L) // 20 Hz deterministic 1v1 sync tick
                if (stateDirty) {
                    stateDirty = false
                    broadcastHostStateNow(currentPhase)
                }
            }
        }
    }

    private fun startTcpHostServer() {
        serverJob = scope.launch {
            runCatching {
                val server = ServerSocket(TCP_PORT)
                while (isActive) {
                    val socket = server.accept()
                    socket.tcpNoDelay = true
                    launch { handleHostClient(socket) }
                }
            }
        }
    }

    private suspend fun handleHostClient(socket: Socket) {
        var boundPlayerId: String? = null
        runCatching {
            val reader = socket.getInputStream().bufferedReader()
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream()))
            while (true) {
                val line = reader.readLine() ?: break
                val pkt = TagZoneJson.decodeFromString(NetPacket.serializer(), line)
                if (pkt is NetPacket.JoinRequest) {
                    if (pkt.roomCode.equals(activeRoomCode, ignoreCase = true)) {
                        // Strict 1v1 Duel 2-player cap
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
                        broadcastHostStateNow(currentPhase)
                    }
                } else {
                    processHostPacket(pkt)
                }
            }
        }
        boundPlayerId?.let {
            clientWriters.remove(it)
            serverPlayers.remove(it)
            broadcastHostStateNow(currentPhase)
        }
        runCatching { socket.close() }
    }

    private fun startUdpTelemetryReceiver() {
        udpTelemetryServerJob = scope.launch {
            runCatching {
                val socket = DatagramSocket(UDP_TELEMETRY_PORT)
                val buf = ByteArray(1024)
                while (isActive) {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val msg = String(packet.data, 0, packet.length).trim()
                    runCatching {
                        val pkt = TagZoneJson.decodeFromString(NetPacket.serializer(), msg)
                        if (pkt is NetPacket.Telemetry) {
                            serverPlayers[pkt.playerId]?.let {
                                serverPlayers[pkt.playerId] = it.copy(
                                    lat = pkt.lat,
                                    lng = pkt.lng,
                                    accuracyM = pkt.accuracyM,
                                    azimuthDeg = pkt.azimuthDeg
                                )
                                stateDirty = true
                            }
                        }
                    }
                }
            }
        }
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
        joinStatus.value = "SEARCHING:Finding 1v1 room $code..."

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
            socket.soTimeout = 600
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
            val addr = InetAddress.getByName(hostIp)
            resolvedHostAddress = addr
            val socket = Socket(addr, TCP_PORT)
            socket.tcpNoDelay = true
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream()))
            val reader = socket.getInputStream().bufferedReader()
            clientWriter = writer

            val joinPkt = NetPacket.JoinRequest(playerId, playerName, code)
            synchronized(writer) {
                writer.write(TagZoneJson.encodeToString(NetPacket.serializer(), joinPkt))
                writer.newLine()
                writer.flush()
            }
            joinStatus.value = "CONNECTED:$hostIp"

            while (true) {
                val line = reader.readLine() ?: break
                val pkt = TagZoneJson.decodeFromString(NetPacket.serializer(), line)
                when (pkt) {
                    is NetPacket.GameStateSync -> {
                        currentPhase = pkt.phase
                        gameState.value = pkt
                        bridge?.pushStateToWebView()
                    }
                    is NetPacket.ShotOutcome -> {
                        if (pkt.shooterId == playerId) {
                            if (pkt.result.hit) playHitSound()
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
        playGunSound(w.id == "AWM" || w.id == "M1887")
        val az = manualAzimuthOverride ?: smoothedAzimuth
        sendPacket(NetPacket.FireShot(playerId, az, manualAds, w.id))
    }

    fun reload() {
        sendPacket(NetPacket.ReloadWeapon(playerId))
    }

    fun activateAbility() {
        sendPacket(NetPacket.UseAbility(playerId))
    }

    private fun sendFastTelemetry(pkt: NetPacket.Telemetry) {
        if (isHost) {
            serverPlayers[pkt.playerId]?.let {
                serverPlayers[pkt.playerId] = it.copy(
                    lat = pkt.lat,
                    lng = pkt.lng,
                    accuracyM = pkt.accuracyM,
                    azimuthDeg = pkt.azimuthDeg
                )
                stateDirty = true
            }
        } else {
            val hostAddr = resolvedHostAddress ?: return
            scope.launch {
                runCatching {
                    val bytes = TagZoneJson.encodeToString(NetPacket.serializer(), pkt).toByteArray()
                    udpClientSocket?.send(DatagramPacket(bytes, bytes.size, hostAddr, UDP_TELEMETRY_PORT))
                }
            }
        }
    }

    fun sendPacket(pkt: NetPacket) {
        if (isHost) {
            processHostPacket(pkt)
        } else {
            scope.launch {
                runCatching {
                    val w = clientWriter ?: return@launch
                    val line = TagZoneJson.encodeToString(NetPacket.serializer(), pkt)
                    synchronized(w) {
                        w.write(line)
                        w.newLine()
                        w.flush()
                    }
                }
            }
        }
    }

    private fun processHostPacket(pkt: NetPacket) {
        when (pkt) {
            is NetPacket.UpdateConfig -> {
                currentConfig = pkt.config.copy(mode = GameModeType.DUEL_1V1)
                if (pkt.config.customRoomCode.trim().length >= 4) {
                    activeRoomCode = pkt.config.customRoomCode.trim().uppercase()
                }
                serverPlayers.replaceAll { _, p -> p.copy(hp = currentConfig.startingHp) }
                broadcastHostStateNow(currentPhase)
            }

            is NetPacket.SwapTeam -> {
                serverPlayers[pkt.targetPlayerId]?.let {
                    serverPlayers[pkt.targetPlayerId] = it.copy(team = pkt.team)
                    broadcastHostStateNow(currentPhase)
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
                    broadcastHostStateNow(currentPhase)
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
                        name = "1v1 BOT",
                        team = TeamId.BRAVO,
                        lat = if (currentLat != 0.0) currentLat + 0.00011 else 0.0,
                        lng = if (currentLng != 0.0) currentLng + 0.00003 else 0.0,
                        azimuthDeg = 180f,
                        hp = 100,
                        armor = 25
                    )
                    broadcastHostStateNow(MatchPhase.IN_MATCH)
                } else {
                    broadcastHostStateNow(MatchPhase.COUNTDOWN)
                    scope.launch {
                        delay(2000)
                        broadcastHostStateNow(MatchPhase.IN_MATCH)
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
                    stateDirty = true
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
                    val outcome = evaluate1v1VirtualCircleHit(shooter, enemy, pkt.azimuthDeg, pkt.ads, weapon)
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
                    val newStatus = if (isEliminated) PlayerStatus.DEAD else PlayerStatus.ALIVE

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

                    killFeedList.add("${shooter.name} [${weapon.id}] -> ${bestTarget.name} (-${weapon.damage})")
                    if (killFeedList.size > 6) killFeedList.removeAt(0)

                    val finalResult = bestOutcome.copy(
                        hit = true,
                        killed = isEliminated,
                        targetId = bestTarget.id,
                        targetName = bestTarget.name,
                        damageDealt = weapon.damage
                    )
                    dispatchShotOutcome(shooter.id, finalResult)

                    if (isEliminated) {
                        broadcastHostStateNow(MatchPhase.RESULT)
                        return
                    }
                } else {
                    val missRes = bestOutcome ?: HitResult(hit = false)
                    dispatchShotOutcome(shooter.id, missRes)
                }

                broadcastHostStateNow(currentPhase)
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
                    broadcastHostStateNow(currentPhase)
                }
            }

            is NetPacket.UseAbility -> {
                val p = serverPlayers[pkt.playerId] ?: return
                if (p.ability == AbilityType.MEDIC_AURA) {
                    serverPlayers[pkt.playerId] = p.copy(hp = min(currentConfig.startingHp, p.hp + 40))
                } else if (p.ability == AbilityType.KINETIC_SHIELD) {
                    serverPlayers[pkt.playerId] = p.copy(armor = min(50, p.armor + 35))
                }
                broadcastHostStateNow(currentPhase)
            }

            else -> {}
        }
    }

    /**
     * 1v1 Precision Virtual Hit-Circle Ballistics:
     * - Calculates exact East/North meter displacement (dx, dy) between both phones.
     * - Virtual Circle Radius R scales with weapon radius, difficulty, ADS stance, and GPS accuracy.
     * - Checks ray-to-circle perpendicular distance d * sin(|bearing - shotAzimuth|) <= R from all 360°.
     */
    private fun evaluate1v1VirtualCircleHit(
        shooter: PlayerState,
        target: PlayerState,
        shotAzimuthDeg: Float,
        ads: Boolean,
        weapon: WeaponSpec
    ): HitResult {
        val stanceFactor = if (ads) 0.78 else 1.0
        val virtualRadius = max(
            4.5,
            min(15.0, weapon.baseHitRadiusM * currentConfig.difficulty.multiplier * stanceFactor + 0.30 * (shooter.accuracyM + target.accuracyM))
        )
        val maxRange = if (ads) weapon.rangeM * 1.25 else weapon.rangeM

        val hasGps = shooter.lat != 0.0 && target.lat != 0.0
        val dx: Double
        val dy: Double
        if (hasGps) {
            val rEarth = 6371000.0
            val dLatRad = Math.PI / 180.0
            val cosLat = cos(shooter.lat * dLatRad)
            dx = (target.lng - shooter.lng) * dLatRad * rEarth * cosLat
            dy = (target.lat - shooter.lat) * dLatRad * rEarth
        } else {
            val oppRad = Math.toRadians(((target.azimuthDeg + 180f) % 360f).toDouble())
            dx = sin(oppRad) * 6.0
            dy = cos(oppRad) * 6.0
        }

        val dist = hypot(dx, dy)
        val effectiveDist = if (dist < 4.0) 4.0 else dist
        val targetBearing = if (dist < 1.5) {
            (target.azimuthDeg + 180f) % 360f
        } else {
            ((Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0).toFloat()
        }

        val angleErr = abs(((targetBearing - shotAzimuthDeg + 540f) % 360f) - 180f).toDouble()

        if (effectiveDist <= 8.0 && angleErr <= 65.0) {
            return HitResult(
                hit = true,
                missMeters = effectiveDist * sin(Math.toRadians(angleErr)),
                radius = virtualRadius,
                distance = effectiveDist
            )
        }

        if (angleErr >= 90.0) {
            return HitResult(hit = false, missMeters = effectiveDist, radius = virtualRadius, distance = effectiveDist)
        }

        val perpMissMeters = effectiveDist * sin(Math.toRadians(angleErr))
        val isHit = effectiveDist <= maxRange && perpMissMeters <= virtualRadius

        return HitResult(
            hit = isHit,
            missMeters = perpMissMeters,
            radius = virtualRadius,
            distance = effectiveDist
        )
    }

    private fun dispatchShotOutcome(shooterId: String, result: HitResult) {
        if (shooterId == playerId) {
            if (result.hit) playHitSound()
            bridge?.pushHitResult(result)
        } else {
            val pkt = NetPacket.ShotOutcome(shooterId, result)
            val line = TagZoneJson.encodeToString(NetPacket.serializer(), pkt)
            scope.launch {
                runCatching {
                    clientWriters[shooterId]?.let { w ->
                        synchronized(w) {
                            w.write(line)
                            w.newLine()
                            w.flush()
                        }
                    }
                }
            }
        }
    }

    private fun broadcastHostStateNow(phase: MatchPhase) {
        currentPhase = phase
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
                runCatching {
                    synchronized(writer) {
                        writer.write(encoded)
                        writer.newLine()
                        writer.flush()
                    }
                }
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
        val diff = runCatching { DifficultyPreset.valueOf(difficulty) }.getOrDefault(DifficultyPreset.NORMAL)
        val cfg = ModeConfig(
            mode = GameModeType.DUEL_1V1,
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
        val currentCfg = (controller.gameState.value?.config ?: ModeConfig()).copy(mode = GameModeType.DUEL_1V1)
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
