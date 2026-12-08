package com.tacticalbr.game.viewmodel

import android.app.Application
import android.os.SystemClock
import com.tacticalbr.game.audio.SoundAndHapticManager
import com.tacticalbr.game.core.RecoilModel
import com.tacticalbr.game.data.Prefs
import com.tacticalbr.game.hud.HudSink
import com.tacticalbr.game.hud.ScreenHud
import com.tacticalbr.game.input.InputEvent
import com.tacticalbr.game.input.TouchInputProvider
import com.tacticalbr.game.location.LocationTracker
import com.tacticalbr.game.location.angularDifference
import com.tacticalbr.game.location.bearingDegrees
import com.tacticalbr.game.location.haversineMeters
import com.tacticalbr.game.model.AbilityType
import com.tacticalbr.game.model.ClientPacket
import com.tacticalbr.game.model.Difficulty
import com.tacticalbr.game.model.FireMode
import com.tacticalbr.game.model.GameMode
import com.tacticalbr.game.model.LootItem
import com.tacticalbr.game.model.LootType
import com.tacticalbr.game.model.ModeConfig
import com.tacticalbr.game.model.Player
import com.tacticalbr.game.model.PlayerState
import com.tacticalbr.game.model.Screen
import com.tacticalbr.game.model.ServerPacket
import com.tacticalbr.game.model.Team
import com.tacticalbr.game.model.UdpDiscoveryPacket
import com.tacticalbr.game.model.UiGripMode
import com.tacticalbr.game.model.WeaponType
import com.tacticalbr.game.network.GameClient
import com.tacticalbr.game.network.LocalGameServer
import com.tacticalbr.game.network.NetHelper
import com.tacticalbr.game.network.NetStatus
import com.tacticalbr.game.sensor.SensorController
import com.tacticalbr.game.service.GameService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

enum class ResultKind { WIN, LOSE, DRAW, HOST_LEFT }

/**
 * MVVM view-model. It lives in [com.tacticalbr.game.TagZoneApp] (application scope) instead of an
 * Activity ViewModelStore, so sockets, the server and sensors survive Activity re-creation.
 *
 * All input comes in through [input] (an InputProvider) and all feedback goes out through [hud]
 * (a HudSink), so gloves / goggles can be plugged in later without touching the game logic.
 */
class GameViewModel(private val app: Application) {

    companion object {
        const val REVIVE_UI_RANGE_M = 5.0     // 2 m rule + 3 m GPS slack (server uses the same)
        private const val REVIVE_HOLD_MS = 4000f
        private const val LOW_HP = 25
        private const val LOOPBACK = "127.0.0.1"
        private const val LOOT_UI_RADIUS_M = 6.0   // 4 m + 2 m slack, same as the server
        private const val LOOT_DWELL_MS = 2000L
        private const val STILL_AFTER_MS = 10_000L
        private val JOIN_REJECTIONS = setOf("Match already started", "Room full", "Host left")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val prefs = Prefs(app)
    val sensors = SensorController(app)
    private val location = LocationTracker(app)
    private val audio = SoundAndHapticManager(app)
    private val server = LocalGameServer()
    private val client = GameClient()
    private val net = NetHelper(app)

    /** Input seam: touch / volume keys / flick all enter the game through here. */
    val input = TouchInputProvider()
    /** Output seam: everything the player should see goes through this sink. */
    val hud: ScreenHud = ScreenHud(scope)
    private val hudSink: HudSink get() = hud

    val localId: String = UUID.randomUUID().toString()

    // ---------------------------------------------------------------- settings / profile
    val name: StateFlow<String> = prefs.name
    val volume: StateFlow<Float> = prefs.volume
    val haptics: StateFlow<Boolean> = prefs.haptics
    val debugHud: StateFlow<Boolean> = prefs.debugHud
    val safetyAccepted: StateFlow<Boolean> = prefs.safetyAccepted
    val online: StateFlow<Boolean> = prefs.online
    val relayUrl: StateFlow<String> = prefs.relayUrl
    val remoteHold: StateFlow<Boolean> = prefs.remoteHold
    val xp: StateFlow<Int> = prefs.xp
    val statMatches: StateFlow<Int> = prefs.matches
    val statWins: StateFlow<Int> = prefs.wins
    val statKills: StateFlow<Int> = prefs.kills

    fun setName(v: String) { prefs.setName(v.take(12)) }
    fun setVolume(v: Float) = prefs.setVolume(v)
    fun setHaptics(v: Boolean) = prefs.setHaptics(v)
    fun setDebugHud(v: Boolean) = prefs.setDebugHud(v)
    fun acceptSafety() = prefs.acceptSafety()
    fun setOnline(v: Boolean) = prefs.setOnline(v)
    fun setRelayUrl(v: String) = prefs.setRelayUrl(v)
    fun setRemoteHold(v: Boolean) = prefs.setRemoteHold(v)

    // ---------------------------------------------------------------- lobby / connection state
    private val _team = MutableStateFlow(Team.RED)
    val team: StateFlow<Team> = _team.asStateFlow()
    private val _weapon = MutableStateFlow(WeaponType.AK47)
    val weapon: StateFlow<WeaponType> = _weapon.asStateFlow()
    private val _ability = MutableStateFlow(AbilityType.MEDIC_AURA)
    val ability: StateFlow<AbilityType> = _ability.asStateFlow()

    private val _inRoom = MutableStateFlow(false)
    private val _onlineRoom = MutableStateFlow(false)
    /** The room I am in runs through the internet relay. */
    val onlineRoom: StateFlow<Boolean> = _onlineRoom.asStateFlow()
    private val _isHost = MutableStateFlow(false)
    val isHost: StateFlow<Boolean> = _isHost.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    val isConnected: StateFlow<Boolean> = client.isConnected
    val rooms = client.discoveredRooms
    private val _netStatus = MutableStateFlow(NetStatus.NONE)
    val netStatus: StateFlow<NetStatus> = _netStatus.asStateFlow()
    val accuracyM = location.accuracyM
    /** The phone's own location comes from a mock (fake GPS) provider. */
    val mockLocation: StateFlow<Boolean> = location.isMock
    private val _countdown = MutableStateFlow<Int?>(null)
    /** 3,2,1,0(GO) at match start, else null. */
    val countdown: StateFlow<Int?> = _countdown.asStateFlow()
    private var countdownJob: Job? = null
    private var closeJob: Job? = null

    private val _gameState = MutableStateFlow<ServerPacket.GameStateSync?>(null)
    val gameState: StateFlow<ServerPacket.GameStateSync?> = _gameState.asStateFlow()

    val me: StateFlow<Player?> = _gameState
        .map { gs -> gs?.players?.firstOrNull { it.id == localId } }
        .stateIn(scope, SharingStarted.Eagerly, null)

    val config: StateFlow<ModeConfig> = _gameState
        .map { it?.config ?: ModeConfig() }
        .stateIn(scope, SharingStarted.Eagerly, ModeConfig())

    val screen: StateFlow<Screen> = combine(_inRoom, _gameState) { inRoom, gs ->
        when {
            !inRoom || gs == null -> Screen.HOME
            gs.matchOver -> Screen.RESULT
            gs.isMatchStarted -> Screen.MATCH
            else -> Screen.LOBBY
        }
    }.stateIn(scope, SharingStarted.Eagerly, Screen.HOME)

    // ---------------------------------------------------------------- sensors / location
    val azimuth = sensors.azimuth
    val elevation = sensors.elevation
    val gripMode: StateFlow<UiGripMode> = sensors.gripMode
    val isCalibrated = sensors.isCalibrated
    val adsActive: StateFlow<Boolean> = sensors.adsActive
    val myLocation = location.currentLatLng
    val hasFix = location.hasFix

    // ---------------------------------------------------------------- combat state
    private val _ammo = MutableStateFlow(WeaponType.AK47.magSize)
    val ammo: StateFlow<Int> = _ammo.asStateFlow()
    private val _spare = MutableStateFlow(WeaponType.AK47.spareMag)
    val spare: StateFlow<Int> = _spare.asStateFlow()
    private val _reloadProgress = MutableStateFlow<Float?>(null)
    /** null = not reloading, else 0..1 */
    val reloadProgress: StateFlow<Float?> = _reloadProgress.asStateFlow()
    private val _abilityCooldownSec = MutableStateFlow(0)
    val abilityCooldownSec: StateFlow<Int> = _abilityCooldownSec.asStateFlow()
    private val _reviveProgress = MutableStateFlow(0f)
    val reviveProgress: StateFlow<Float> = _reviveProgress.asStateFlow()
    private val _aimTrim = MutableStateFlow(0f)
    val aimTrim: StateFlow<Float> = _aimTrim.asStateFlow()
    private val _firing = MutableStateFlow(false)
    val firing: StateFlow<Boolean> = _firing.asStateFlow()
    private val _spread = MutableStateFlow(0f)
    /** Current recoil spread in degrees (crosshair gap). */
    val spread: StateFlow<Float> = _spread.asStateFlow()

    private val _zone = MutableStateFlow<ServerPacket.ZoneState?>(null)
    val zone: StateFlow<ServerPacket.ZoneState?> = _zone.asStateFlow()
    /** Metres to the zone edge: positive inside, negative outside, null = no zone. */
    val zoneEdgeM: StateFlow<Float?> = combine(_zone, location.currentLatLng) { z, ll ->
        if (z == null || !location.hasFix.value) null
        else (z.radiusM - haversineMeters(z.centreLat, z.centreLng, ll.first, ll.second)).toFloat()
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private val _xpGain = MutableStateFlow(0)
    /** XP earned by the match that just ended (Result screen). */
    val xpGain: StateFlow<Int> = _xpGain.asStateFlow()

    private val _spectateId = MutableStateFlow<String?>(null)
    /** Dead in DM / BR: whose radar to follow. */
    val spectateTarget: StateFlow<Player?> = combine(_gameState, _spectateId, me) { gs, id, self ->
        if (gs == null || self == null || self.state != PlayerState.DEAD) null
        else {
            val c = spectateCandidates(gs, self)
            c.firstOrNull { it.id == id } ?: c.firstOrNull()
        }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    private fun computeResult(gs: ServerPacket.GameStateSync?, self: Player?): ResultKind = when {
        gs == null -> ResultKind.DRAW
        gs.hostLeft -> ResultKind.HOST_LEFT
        gs.winnerId != null -> if (gs.winnerId == localId) ResultKind.WIN else ResultKind.LOSE
        gs.winnerTeam != null && gs.config.mode == GameMode.BATTLE_ROYALE && gs.config.brSolo -> ResultKind.LOSE
        gs.winnerTeam != null -> if (gs.winnerTeam == self?.team) ResultKind.WIN else ResultKind.LOSE
        else -> ResultKind.DRAW
    }

    val result: StateFlow<ResultKind> = combine(_gameState, me) { gs, self -> computeResult(gs, self) }
        .stateIn(scope, SharingStarted.Eagerly, ResultKind.DRAW)

    /** Nearest knocked teammate inside revive range (live GPS), with distance. */
    val nearbyKnocked: StateFlow<Pair<Player, Double>?> = combine(_gameState, location.currentLatLng) { gs, ll ->
        val self = gs?.players?.firstOrNull { it.id == localId }
        if (gs == null || self == null || self.state != PlayerState.ALIVE || !location.hasFix.value) null
        else gs.players
            .filter { it.id != self.id && !it.isDummy && sameSide(gs.config, self, it) &&
                it.state == PlayerState.KNOCKED && it.hasFix }
            .map { it to haversineMeters(ll.first, ll.second, it.lat, it.lng) }
            .filter { it.second <= REVIVE_UI_RANGE_M }
            .minByOrNull { it.second }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    @Volatile private var triggerHeld = false
    @Volatile private var lastShotAt = 0L
    private var fireJob: Job? = null
    private var reloadJob: Job? = null
    private var cooldownJob: Job? = null
    private var pulseJob: Job? = null
    private var reviveJob: Job? = null
    private var spreadJob: Job? = null
    private var matchActive = false
    private var wasKnocked = false
    private var lastMyAmmoWeapon = WeaponType.AK47
    private var shotSeq = 0
    private val pendingShots = ArrayDeque<Pair<Int, Long>>()
    private val recoil = RecoilModel()
    private var reloadStartAt = 0L
    private var xpAwarded = false
    private var lootTarget = -1
    private var lootSince = 0L
    private var lootTickAt = 0L
    private var lastMovingAt = 0L

    init {
        prefs.volume.onEach { audio.volume = it }.launchIn(scope)
        prefs.haptics.onEach { audio.hapticsEnabled = it }.launchIn(scope)
        prefs.remoteHold.onEach { sensors.remoteHold = it }.launchIn(scope)

        input.events.onEach { handleInput(it) }.launchIn(scope)
        sensors.onReloadFlick.onEach { input.reload() }.launchIn(scope)
        sensors.adsActive.onEach { a ->
            hudSink.onScoped(a && matchActive)
            if (a && matchActive) audio.playScopeTick()
        }.launchIn(scope)
        client.incomingEvents.onEach { handleServer(it) }.launchIn(scope)
        client.connectionLost.onEach { onHostGone() }.launchIn(scope)

        // POSITION packets: 1 s, 500 ms while moving. Also drives the "still" battery saver.
        scope.launch {
            while (isActive) {
                val moving = isMoving()
                val now = SystemClock.elapsedRealtime()
                if (moving || triggerHeld) lastMovingAt = now
                location.setStill(now - lastMovingAt > STILL_AFTER_MS)
                if (_inRoom.value && client.isConnected.value) sendLocationNow()
                delay(if (moving) 500L else 1000L)
            }
        }
        scope.launch {
            while (isActive) { _netStatus.value = net.status(); delay(2000L) }
        }
        // Zone warning (beep + haptic every second while outside) and loot ring.
        scope.launch {
            while (isActive) {
                delay(1000L)
                val edge = zoneEdgeM.value
                if (matchActive && edge != null && edge < 0f && me.value?.state == PlayerState.ALIVE) audio.playZoneWarning()
            }
        }
        scope.launch {
            while (isActive) { delay(100L); updateLootRing() }
        }
        // Self-state side effects (heartbeat, knocked vibration, match start/stop).
        me.onEach { onMeChanged(it) }.launchIn(scope)
        screen.onEach { onScreen(it) }.launchIn(scope)
    }

    private fun isMoving(): Boolean = sensors.moving.value || location.speedMps.value > 1.0f

    private suspend fun sendLocationNow() {
        val (lat, lng) = location.currentLatLng.value
        client.sendPacket(
            ClientPacket.LocationUpdate(
                localId, lat, lng, azimuth.value, elevation.value,
                location.accuracyM.value, location.speedMps.value, location.bearingDeg.value,
                location.isMock.value
            )
        )
    }

    // ---------------------------------------------------------------- lifecycle hooks
    fun onPermissionsChanged() { location.startTracking() }
    fun onForeground() { sensors.startListening(); location.startTracking() }
    fun onBackground() { if (!matchActive) sensors.stopListening() }
    fun consumeNotice() { _notice.value = null }
    fun skipCalibration() = sensors.markCalibrated()

    // ---------------------------------------------------------------- home / lobby
    private fun launchBusy(block: suspend () -> Unit) {
        if (_busy.value) return
        scope.launch {
            _busy.value = true
            try { block() } finally { _busy.value = false }
        }
    }

    private suspend fun startServer() {
        closeJob?.join()
        withContext(Dispatchers.IO) { server.start("${name.value}'s room") }
        _isHost.value = true
    }

    private fun relayBase(): String? {
        val u = relayUrl.value.trim()
        if (u.isEmpty()) { _notice.value = "Settings me 'Online server URL' daalo (relay/README dekho)"; return null }
        return u
    }

    /** Starts the local server and, in online mode, registers the room on the relay (new code if taken). */
    private suspend fun startHosting(wantOnline: Boolean): Boolean {
        startServer()
        if (!wantOnline) { _onlineRoom.value = false; return true }
        val base = relayBase()
        if (base == null) { server.stop(); _isHost.value = false; return false }
        var tries = 0
        while (tries < 5) {
            val ok = try { server.attachRelay(base) } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _notice.value = "Online server se connect nahi hua (${e.message ?: "timeout"})"
                server.stop(); _isHost.value = false
                return false
            }
            if (ok) { _onlineRoom.value = true; return true }
            tries++
            server.stop()                       // code was taken on the relay: restart with a new random code
            startServer()
        }
        _notice.value = "Online room ban nahi paya, dobara try karo"
        server.stop(); _isHost.value = false
        return false
    }

    /** [teamSize]: 1 = 1v1 duel, 2 = 2v2, 0 = custom room (any teams, friends and enemies join by code). */
    fun createRoom(teamSize: Int = 0) = launchBusy {
        if (!startHosting(online.value)) return@launchBusy
        connectTo(LOOPBACK, LocalGameServer.WS_PORT, host = true, expectCode = null)
        if (_inRoom.value && teamSize > 0) {
            withTimeoutOrNull(2000L) { _gameState.first { it != null } }
            client.sendPacket(ClientPacket.ConfigureRoom(localId, ModeConfig(mode = GameMode.ELIMINATION, teamSize = teamSize)))
        }
    }

    /** Home -> TRAINING: own room, mode TRAINING, started right away with the dummy 15 m ahead. */
    fun startTraining() = launchBusy {
        _onlineRoom.value = false
        startServer()
        connectTo(LOOPBACK, LocalGameServer.WS_PORT, host = true, expectCode = null)
        if (!_inRoom.value) return@launchBusy
        sendLocationNow()
        client.sendPacket(ClientPacket.ConfigureRoom(localId, ModeConfig(mode = GameMode.TRAINING)))
        withTimeoutOrNull(2000L) { _gameState.first { it?.config?.mode == GameMode.TRAINING } }
        client.sendPacket(ClientPacket.StartMatchRequest(localId))
    }

    // ---- nearby rooms list (Join sheet keeps this running)
    fun startScan() = client.startDiscovery()
    fun stopScan() = client.stopDiscovery()

    fun joinRoom(room: UdpDiscoveryPacket) = launchBusy {
        client.stopDiscovery()
        _isHost.value = false
        _onlineRoom.value = false
        connectTo(room.hostIp, room.port, host = false, expectCode = room.roomCode)
    }

    private suspend fun joinViaRelay(code: String) {
        val base = relayBase() ?: return
        _onlineRoom.value = true
        val wss = base.trimEnd('/') + "/join?code=$code"
        connectTo("", 0, host = false, expectCode = code, url = wss)
        if (!_inRoom.value) _onlineRoom.value = false
    }

    /** Type the 4-digit code: online mode = relay; Wi-Fi mode = broadcast, hotspot gateway, then relay as fallback. */
    fun joinByCode(code: String) = launchBusy {
        _isHost.value = false
        if (online.value) { joinViaRelay(code); return@launchBusy }
        _onlineRoom.value = false
        val room = scanFor(3500L) { it.roomCode == code }
        if (room != null) { connectTo(room.hostIp, room.port, false, code); return@launchBusy }
        val gw = net.gatewayIp()
        if (gw != null) {
            connectTo(gw, LocalGameServer.WS_PORT, false, code)
            if (_inRoom.value) return@launchBusy
        }
        if (relayUrl.value.isNotBlank()) { _notice.value = null; joinViaRelay(code) }
        else _notice.value = "Room $code nahi mila. Same hotspot/Wi-Fi par ho? Ya Online mode ON karo."
    }

    /** One tap: first room found nearby, else the hotspot owner (gateway). */
    fun quickJoin() = launchBusy {
        _isHost.value = false
        _onlineRoom.value = false
        val room = scanFor(3500L) { true }
        if (room != null) { connectTo(room.hostIp, room.port, false, room.roomCode); return@launchBusy }
        val gw = net.gatewayIp()
        if (gw != null) connectTo(gw, LocalGameServer.WS_PORT, false, null)
        else _notice.value = "Koi room nahi mila. Dost CREATE kare, aur tum uske hotspot/Wi-Fi par aao (ya Online code se judo)."
    }

    fun joinByIp(ip: String) = launchBusy {
        _isHost.value = false
        _onlineRoom.value = false
        connectTo(ip.trim(), LocalGameServer.WS_PORT, host = false, expectCode = null)
    }

    private suspend fun scanFor(timeoutMs: Long, match: (UdpDiscoveryPacket) -> Boolean): UdpDiscoveryPacket? {
        client.startDiscovery()
        val list = withTimeoutOrNull(timeoutMs) { client.discoveredRooms.first { l -> l.any(match) } }
        client.stopDiscovery()
        return list?.firstOrNull(match)
    }

    private suspend fun connectTo(ip: String, port: Int, host: Boolean, expectCode: String?, url: String? = null) {
        try {
            _gameState.value = null
            client.connect(ip, port, joinPacket(), url)
            _inRoom.value = true
            resetCombat()
            if (expectCode != null) {
                val first = withTimeoutOrNull(3000L) { _gameState.first { it != null } }
                if (first != null && first.roomCode != expectCode) {
                    leaveRoom()
                    _notice.value = "Ye room $expectCode nahi hai (mila: ${first.roomCode})"
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            client.disconnect()
            _inRoom.value = false
            _notice.value = "Connect nahi hua. Same hotspot/Wi-Fi par ho? (${e.message ?: "timeout"})"
            if (host) { server.stop(); _isHost.value = false }
        }
    }

    /** Text for the Android share sheet. */
    fun inviteText(): String {
        val gs = _gameState.value
        val code = gs?.roomCode ?: ""
        val ip = gs?.hostIp ?: ""
        return "TAG ZONE khelo! Mere hotspot / Wi-Fi se judo, app me JOIN ROOM -> code $code" +
            (if (ip.isNotBlank()) " (ya host IP $ip)" else "")
    }

    private fun joinPacket() = ClientPacket.JoinLobby(
        playerId = localId, name = name.value.ifBlank { "Player" }, team = _team.value,
        weapon = _weapon.value, ability = _ability.value, isHost = _isHost.value
    )

    fun leaveRoom() {
        cancelCombat()
        client.disconnect()
        if (_isHost.value) {
            // tell the others "Host left" first, then close the sockets
            closeJob = scope.launch(Dispatchers.IO) { server.closeRoom() }
        }
        _isHost.value = false
        _inRoom.value = false
        _onlineRoom.value = false
        _gameState.value = null
        _zone.value = null
        GameService.stop(app)
    }

    /** Every reconnect attempt failed: the host is gone. */
    private fun onHostGone() {
        if (!_inRoom.value || _isHost.value) return
        val gs = _gameState.value
        if (gs != null && gs.isMatchStarted && !gs.matchOver) {
            _gameState.value = gs.copy(matchOver = true, hostLeft = true, endReason = "Host left")
        } else {
            leaveRoom()
            _notice.value = "Host room chhod gaya (Host left)"
        }
    }

    fun selectTeam(t: Team) { _team.value = t; pushLoadout() }
    fun cycleWeapon(dir: Int) {
        val all = WeaponType.values()
        _weapon.value = all[(all.indexOf(_weapon.value) + dir + all.size) % all.size]
        pushLoadout()
    }
    fun cycleAbility(dir: Int) {
        val all = AbilityType.values()
        _ability.value = all[(all.indexOf(_ability.value) + dir + all.size) % all.size]
        pushLoadout()
    }

    private fun pushLoadout() {
        if (!_inRoom.value) return
        scope.launch { client.sendPacket(ClientPacket.UpdateLoadout(localId, _team.value, _weapon.value, _ability.value)) }
    }

    fun toggleReady() {
        val now = me.value?.ready ?: false
        scope.launch { client.sendPacket(ClientPacket.SetReady(localId, !now)) }
    }

    fun startMatch() {
        scope.launch {
            sendLocationNow()
            client.sendPacket(ClientPacket.StartMatchRequest(localId))
        }
    }
    fun rematch() { scope.launch { client.sendPacket(ClientPacket.ReturnToLobby(localId)) } }

    // ---- host-only lobby settings
    fun updateConfig(change: (ModeConfig) -> ModeConfig) {
        if (!_isHost.value) return
        val c = change(config.value)
        scope.launch { client.sendPacket(ClientPacket.ConfigureRoom(localId, c)) }
    }

    fun setMode(m: GameMode) = updateConfig {
        it.copy(mode = m, lootEnabled = when (m) {
            GameMode.BATTLE_ROYALE -> true
            GameMode.TRAINING -> false
            else -> it.lootEnabled
        })
    }
    /** 1v1 / 2v2 / custom (0): Elimination or Deathmatch with a fixed team size. */
    fun setFormat(teamSize: Int) = updateConfig {
        it.copy(mode = if (it.mode == GameMode.DEATHMATCH) GameMode.DEATHMATCH else GameMode.ELIMINATION, teamSize = teamSize)
    }
    fun setDifficulty(d: Difficulty) = updateConfig { it.copy(difficulty = d) }
    fun setZoneRadius(m: Int) = updateConfig { it.copy(zoneRadiusM = m.coerceIn(50, 300)) }
    fun setLoot(on: Boolean) = updateConfig { it.copy(lootEnabled = on) }
    fun setBrSolo(on: Boolean) = updateConfig { it.copy(brSolo = on) }
    fun setDummyWalks(on: Boolean) = updateConfig { it.copy(dummyWalks = on) }
    fun setZoneCentreHere() {
        if (!location.hasFix.value) { _notice.value = "GPS fix nahi hai"; return }
        val (la, ln) = location.currentLatLng.value
        updateConfig { it.copy(zoneCentreLat = la, zoneCentreLng = ln) }
    }
    fun clearZoneCentre() = updateConfig { it.copy(zoneCentreLat = 0.0, zoneCentreLng = 0.0) }
    /** Training lobby: put the dummy 15 m in front of me (also VOL- during the match). */
    fun placeDummy() { scope.launch { sendLocationNow(); client.sendPacket(ClientPacket.PlaceDummy(localId)) } }

    // ---------------------------------------------------------------- input routing
    private fun handleInput(e: InputEvent) {
        when (e) {
            InputEvent.FireDown -> onTriggerPressed()
            InputEvent.FireUp -> onTriggerReleased()
            InputEvent.Reload -> reloadWeapon()
            InputEvent.Ability -> activateAbility()
            InputEvent.Ping -> sendPing()
            is InputEvent.AimTrim -> _aimTrim.value = e.deg.coerceIn(-10f, 10f)
        }
    }

    // ---------------------------------------------------------------- firing
    private fun onTriggerPressed() {
        val self = me.value ?: return
        triggerHeld = true
        if (self.state == PlayerState.DEAD) { cycleSpectate(); return }
        if (self.state != PlayerState.ALIVE) return
        if (nearbyKnocked.value != null) { startRevive(); return }
        if (fireJob?.isActive == true) return
        fireJob = scope.launch {
            val w = self.weapon
            _firing.value = true
            try {
                when (w.fireMode) {
                    FireMode.AUTO -> {
                        while (isActive && triggerHeld) {
                            if (nearbyKnocked.value != null) break
                            if (!tryFire(w)) { if (_ammo.value <= 0 && _reloadProgress.value == null) audio.playEmptyOrJammed(); break }
                            delay(w.fireRateMs)
                        }
                    }
                    FireMode.SINGLE -> {
                        if (!tryFire(w) && _ammo.value <= 0 && _reloadProgress.value == null) audio.playEmptyOrJammed()
                    }
                    FireMode.BURST -> {
                        var n = 0
                        while (isActive && n < w.burstCount) {
                            if (!tryFire(w)) break
                            n++
                            delay(w.fireRateMs)
                        }
                    }
                }
            } finally { _firing.value = false }
        }
    }

    private fun onTriggerReleased() {
        triggerHeld = false
        _aimTrim.value = 0f
        reviveJob?.cancel(); reviveJob = null
        _reviveProgress.value = 0f
    }

    private suspend fun tryFire(w: WeaponType): Boolean {
        val self = me.value ?: return false
        if (self.state != PlayerState.ALIVE) return false
        if (self.isJammed) { audio.playEmptyOrJammed(); return false }
        if (_countdown.value != null) return false
        if (_reloadProgress.value != null || _ammo.value <= 0) return false
        val now = SystemClock.elapsedRealtime()
        if (now - lastShotAt < w.fireRateMs) return false   // single-shot cooldown (AWM 1.5s)
        lastShotAt = now
        _ammo.update { it - 1 }
        shotSeq++
        pendingShots.addLast(shotSeq to now)
        recoil.onShot(now, w)
        _spread.value = recoil.spreadDeg
        startSpreadDecay(w)
        audio.playGunFire(w)
        val (lat, lng) = location.currentLatLng.value
        val az = ((azimuth.value + _aimTrim.value) % 360f + 360f) % 360f
        client.sendPacket(
            ClientPacket.FireEvent(
                localId, w, lat, lng, az, elevation.value, System.currentTimeMillis(),
                adsActive = sensors.adsActive.value, moving = isMoving(), seq = shotSeq
            )
        )
        return true
    }

    private fun startSpreadDecay(w: WeaponType) {
        if (spreadJob?.isActive == true) return
        spreadJob = scope.launch {
            while (isActive) {
                delay(100L)
                val s = recoil.spreadAt(SystemClock.elapsedRealtime(), me.value?.weapon ?: w)
                _spread.value = s
                if (s <= 0.01f) break
            }
            _spread.value = 0f
        }
    }

    private fun reloadWeapon() {
        val self = me.value ?: return
        if (!matchActive || self.state != PlayerState.ALIVE) return
        val w = self.weapon
        if (_reloadProgress.value != null || _ammo.value >= w.magSize || _spare.value <= 0) return
        audio.playReload()
        reloadStartAt = SystemClock.elapsedRealtime()
        _reloadProgress.value = 0f
        scope.launch { client.sendPacket(ClientPacket.ReloadRequest(localId)) }
        reloadJob?.cancel()
        // The server finishes the reload and answers with AmmoSync; this ring is only the visual.
        reloadJob = scope.launch {
            while (isActive) {
                val p = (SystemClock.elapsedRealtime() - reloadStartAt).toFloat() / w.reloadTimeMs
                if (p >= 1.25f) break
                _reloadProgress.value = p.coerceAtMost(0.99f)
                delay(50L)
            }
            _reloadProgress.value = null
        }
    }

    // ---------------------------------------------------------------- abilities / ping / revive
    private fun activateAbility() {
        val self = me.value ?: return
        if (!matchActive || self.state != PlayerState.ALIVE || _abilityCooldownSec.value > 0) return
        val a = self.ability
        scope.launch { client.sendPacket(ClientPacket.ActivateAbility(localId, a)) }
        audio.playSonarBeep()
        cooldownJob?.cancel()
        cooldownJob = scope.launch {
            _abilityCooldownSec.value = (a.cooldownMs / 1000).toInt()
            while (_abilityCooldownSec.value > 0) { delay(1000L); _abilityCooldownSec.update { it - 1 } }
        }
        if (a == AbilityType.HUNTER_PULSE) startHunterPulse(a.durationMs)
    }

    private fun sendPing() {
        if (!matchActive) return
        scope.launch { client.sendPacket(ClientPacket.PingBackup(localId)) } // Training: re-places the dummy
        audio.playSonarBeep()
    }

    private fun startRevive() {
        if (reviveJob?.isActive == true) return
        reviveJob = scope.launch {
            _reviveProgress.value = 0f
            var targetId: String? = null
            while (isActive && triggerHeld) {
                val t = nearbyKnocked.value?.first ?: break
                if (targetId != t.id) { targetId = t.id; _reviveProgress.value = 0f }
                client.sendPacket(ClientPacket.ReviveProgress(localId, t.id, 100L))
                _reviveProgress.update { (it + 100f / REVIVE_HOLD_MS).coerceAtMost(1f) }
                delay(100L)
            }
            _reviveProgress.value = 0f
        }
    }

    /** Radar Pulse: beeps faster the closer the barrel is to an enemy. */
    private fun startHunterPulse(durationMs: Long) {
        pulseJob?.cancel()
        pulseJob = scope.launch {
            val end = SystemClock.elapsedRealtime() + durationMs
            while (isActive && SystemClock.elapsedRealtime() < end) {
                val diff = closestEnemyAngle()
                if (diff != null && diff <= 15f) {
                    audio.playSonarBeep()
                    delay(150L + (850L * (diff / 15f)).toLong())
                } else delay(100L)
            }
        }
    }

    private fun closestEnemyAngle(): Float? {
        val self = me.value ?: return null
        val gs = _gameState.value ?: return null
        val (lat, lng) = location.currentLatLng.value
        if (!location.hasFix.value) return null
        return gs.players
            .filter { isEnemyOf(gs.config, self, it) && it.state == PlayerState.ALIVE && it.hasFix }
            .minOfOrNull { angularDifference(azimuth.value, bearingDegrees(lat, lng, it.lat, it.lng)) }
    }

    // ---------------------------------------------------------------- spectator
    private fun spectateCandidates(gs: ServerPacket.GameStateSync, self: Player): List<Player> {
        val alive = gs.players.filter { !it.isDummy && it.id != self.id && it.state != PlayerState.DEAD }
        val mates = alive.filter { sameSide(gs.config, self, it) }
        return if (mates.isNotEmpty()) mates else alive
    }

    fun cycleSpectate() {
        val gs = _gameState.value ?: return
        val self = me.value ?: return
        val c = spectateCandidates(gs, self)
        if (c.isEmpty()) return
        val i = c.indexOfFirst { it.id == _spectateId.value }
        _spectateId.value = c[(i + 1).mod(c.size)].id
    }

    // ---------------------------------------------------------------- loot ring (visual only; the server claims)
    private fun updateLootRing() {
        val gs = _gameState.value
        val self = me.value
        if (!matchActive || gs == null || self == null || self.state != PlayerState.ALIVE ||
            !location.hasFix.value || gs.loot.isEmpty()
        ) {
            lootTarget = -1
            hudSink.onLootProgress(0f, null)
            return
        }
        val (lat, lng) = location.currentLatLng.value
        var near: LootItem? = null
        var nearD = Double.MAX_VALUE
        for (item in gs.loot) {
            val d = haversineMeters(lat, lng, item.lat, item.lng)
            if (d <= LOOT_UI_RADIUS_M && d < nearD) { near = item; nearD = d }
        }
        if (near == null) { lootTarget = -1; hudSink.onLootProgress(0f, null); return }
        val now = SystemClock.elapsedRealtime()
        if (lootTarget != near.id) { lootTarget = near.id; lootSince = now; lootTickAt = now }
        val p = ((now - lootSince).toFloat() / LOOT_DWELL_MS).coerceIn(0f, 1f)
        if (now - lootTickAt >= 500L) { lootTickAt = now; audio.playLootTick() }
        hudSink.onLootProgress(p, near.kind.displayName)
    }

    // ---------------------------------------------------------------- server events
    private fun handleServer(e: ServerPacket) {
        when (e) {
            is ServerPacket.GameStateSync -> {
                if (e.hostLeft && !e.isMatchStarted) {
                    if (_inRoom.value && !_isHost.value) { leaveRoom(); _notice.value = "Host room chhod gaya (Host left)" }
                } else _gameState.value = e
            }
            is ServerPacket.HitConfirmed -> if (e.shooterId == localId) {
                audio.playHitMarker()
                hudSink.onHitMarker(e.damageDealt, e.isKnock)
                if (e.isKnock) hudSink.onBanner("ENEMY KNOCKED!", "${e.targetName} ${e.distanceMeters}m")
            }
            is ServerPacket.HitResult -> if (e.shooterId == localId) {
                hudSink.onHitResult(e.hit, e.missMeters, e.radius, e.distance)
            }
            is ServerPacket.DamageTaken -> if (e.targetId == localId) {
                audio.playDamageTaken()
                hudSink.onDamageTaken(e.fromBearing, e.damage)
            }
            is ServerPacket.PlayerKnocked -> audio.playVoiceAlert(true)
            is ServerPacket.PlayerRevived -> {
                audio.playVoiceAlert(false)
                if (e.targetId == localId) hudSink.onBanner("REVIVED", "by ${e.reviverName}")
                _reviveProgress.value = 0f
            }
            is ServerPacket.PingAlert -> {
                audio.playSonarBeep()
                hudSink.onBanner("BACKUP!", "${e.playerName} needs help")
            }
            is ServerPacket.KillFeedEvent -> hudSink.onKillFeed(e.message, e.shooterId == localId)
            is ServerPacket.ZoneState -> _zone.value = e
            is ServerPacket.LootSpawn -> Unit // the loot list also travels inside every GameStateSync
            is ServerPacket.LootClaimed -> if (e.playerId == localId) {
                audio.playLootPickup()
                val w = e.weapon
                hudSink.onBanner(
                    if (e.kind == LootType.WEAPON_CRATE && w != null) "NEW GUN: ${w.displayName}" else e.kind.displayName.uppercase(),
                    "loot mil gaya"
                )
            }
            is ServerPacket.AmmoSync -> if (e.playerId == localId) onAmmoSync(e)
            is ServerPacket.Rejected -> {
                _notice.value = e.reason
                if (e.reason in JOIN_REJECTIONS) leaveRoom()
            }
        }
    }

    /** Server ammo is the truth; shots still in flight (sent but not yet processed) are subtracted. */
    private fun onAmmoSync(e: ServerPacket.AmmoSync) {
        val now = SystemClock.elapsedRealtime()
        while (pendingShots.isNotEmpty() &&
            (pendingShots.first().first <= e.lastSeq || now - pendingShots.first().second > 600L)
        ) pendingShots.removeFirst()
        _ammo.value = (e.ammo - pendingShots.size).coerceAtLeast(0)
        _spare.value = e.spare
        if (e.weapon != lastMyAmmoWeapon) { lastMyAmmoWeapon = e.weapon; recoil.reset(); _spread.value = 0f }
        if (!e.reloading && now - reloadStartAt > 300L) {
            reloadJob?.cancel()
            _reloadProgress.value = null
        }
    }

    private fun onMeChanged(p: Player?) {
        if (p == null) { audio.setLowHealthHeartbeat(false); audio.setKnockedVibration(false); return }
        audio.setLowHealthHeartbeat(matchActive && p.state == PlayerState.ALIVE && p.health < LOW_HP)
        val knocked = p.state == PlayerState.KNOCKED
        if (knocked != wasKnocked) { wasKnocked = knocked; audio.setKnockedVibration(knocked && matchActive) }
        if (knocked || p.state == PlayerState.DEAD) { triggerHeld = false; _firing.value = false }
        // Weapon changed in lobby -> refill mag for the new gun.
        if (!matchActive && p.weapon != lastMyAmmoWeapon) { lastMyAmmoWeapon = p.weapon; resetCombat() }
    }

    private fun onScreen(s: Screen) {
        val nowActive = s == Screen.MATCH
        if (nowActive && !matchActive) {
            matchActive = true
            xpAwarded = false
            _xpGain.value = 0
            _spectateId.value = null
            resetCombat()
            sensors.startListening()
            GameService.start(app)
            countdownJob?.cancel()
            countdownJob = scope.launch {
                for (n in 3 downTo 0) { _countdown.value = n; audio.playCountdownBeep(); delay(1000L) }
                _countdown.value = null
            }
        } else if (!nowActive && matchActive) {
            matchActive = false
            countdownJob?.cancel(); _countdown.value = null
            cancelCombat()
            audio.setLowHealthHeartbeat(false); audio.setKnockedVibration(false)
            if (s != Screen.HOME) GameService.stop(app)
        }
        if (s == Screen.RESULT && !xpAwarded) {
            xpAwarded = true
            val gs = _gameState.value
            val self = me.value
            if (gs != null && self != null && gs.config.mode != GameMode.TRAINING && !gs.hostLeft) {
                _xpGain.value = prefs.recordMatch(self.kills, computeResult(gs, self) == ResultKind.WIN)
            }
        }
    }

    // ---------------------------------------------------------------- reset
    private fun resetCombat() {
        val w = me.value?.weapon ?: _weapon.value
        lastMyAmmoWeapon = w
        _ammo.value = w.magSize
        _spare.value = w.spareMag
        _reloadProgress.value = null
        _abilityCooldownSec.value = 0
        _reviveProgress.value = 0f
        _zone.value = null
        _spread.value = 0f
        recoil.reset()
        shotSeq = 0
        pendingShots.clear()
        hudSink.clear()
        lastShotAt = 0L
        lootTarget = -1
    }

    private fun cancelCombat() {
        triggerHeld = false
        listOf(fireJob, reloadJob, cooldownJob, pulseJob, reviveJob, spreadJob).forEach { it?.cancel() }
        _firing.value = false
        _reloadProgress.value = null
        _spread.value = 0f
    }

    fun release() {
        cancelCombat()
        sensors.stopListening(); location.stopTracking()
        client.release(); server.stop(); audio.release()
    }
}

/** Same squad? Solo Battle Royale = nobody except yourself. */
fun sameSide(cfg: ModeConfig, a: Player, b: Player): Boolean =
    if (cfg.mode == GameMode.BATTLE_ROYALE && cfg.brSolo) a.id == b.id else a.team == b.team

/** Can [a] shoot [b]? Mirrors the server rule (Training: only the dummy). */
fun isEnemyOf(cfg: ModeConfig, a: Player, b: Player): Boolean {
    if (a.id == b.id) return false
    return when (cfg.mode) {
        GameMode.TRAINING -> b.isDummy && !a.isDummy
        GameMode.BATTLE_ROYALE -> if (cfg.brSolo) !b.isDummy else a.team != b.team
        GameMode.ELIMINATION, GameMode.DEATHMATCH -> a.team != b.team
    }
}
