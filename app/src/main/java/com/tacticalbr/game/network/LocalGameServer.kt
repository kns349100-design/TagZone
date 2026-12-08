package com.tacticalbr.game.network

import com.tacticalbr.game.core.Out
import com.tacticalbr.game.core.ServerEngine
import com.tacticalbr.game.model.ClientPacket
import com.tacticalbr.game.model.PacketJson
import com.tacticalbr.game.model.ServerPacket
import com.tacticalbr.game.model.UdpDiscoveryPacket
import android.util.Log
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Authoritative game server running on the HOST phone (Wi-Fi hotspot).
 *  - UDP discovery broadcast (port 8888) carrying the 4-digit room code
 *  - Ktor Netty WebSocket on port 8080, route /game
 *  - 1s tick (timers, win check) + 500ms state sync
 * The host phone also plays: it connects to itself through GameClient on 127.0.0.1.
 */
class LocalGameServer {

    companion object {
        const val WS_PORT = 8080
        const val WS_PATH = "/game"
        private const val DISCOVERY_PORT = 8888
        private const val FALLBACK_IP = "192.168.43.1"
        const val COUNTDOWN_MS = ServerEngine.COUNTDOWN_MS
        private const val ENGINE_TICK_MS = 100L
        private const val SYNC_EVERY_TICKS = 5
    }

    /** All game rules live in [ServerEngine]; this class is only sockets + timers. */
    @Volatile private var game = ServerEngine()
    /** One connected phone: a local WebSocket or a remote player coming through the online relay. */
    private class Conn(val sender: suspend (String) -> Unit) {
        @Volatile var boundId: String? = null
    }
    private val sessions = ConcurrentHashMap<String, Conn>()      // playerId -> connection
    private val relayConns = ConcurrentHashMap<String, Conn>()    // relay connId -> connection
    private var relay: RelayHost? = null

    @Volatile var roomCode: String = ""; private set
    @Volatile private var roomName = ""
    @Volatile private var hostIp = FALLBACK_IP

    private var scope: CoroutineScope? = null
    private var engine: NettyApplicationEngine? = null

    // ------------------------------------------------------------------ lifecycle

    @Synchronized
    fun start(roomName: String): String {
        if (engine != null) return roomCode
        this.roomName = roomName
        roomCode = String.format("%04d", Random.nextInt(0, 10000))
        hostIp = detectHostIp() ?: FALLBACK_IP
        val g = ServerEngine()
        g.roomCode = roomCode; g.roomName = roomName; g.hostIp = hostIp
        game = g
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc

        val server = embeddedServer(Netty, port = WS_PORT) {
            install(WebSockets) {
                pingPeriodMillis = 5_000L
                timeoutMillis = 15_000L
                maxFrameSize = Long.MAX_VALUE
                masking = false
            }
            routing {
                webSocket(WS_PATH) { handleSession(this) }
            }
        }
        server.start(wait = false)
        engine = server

        sc.launch { discoveryLoop() }
        sc.launch {
            var n = 0
            while (isActive) {
                delay(ENGINE_TICK_MS)
                try {
                    sendAll(game.tick())
                    n++
                    if (n % SYNC_EVERY_TICKS == 0) broadcastSync()
                } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            }
        }
        return roomCode
    }

    /** Tell everybody "Host left" (Result screen / back to Home), then close the sockets. */
    suspend fun closeRoom() {
        try { sendAll(game.shutdown()) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        delay(400L)
        stop()
    }

    /**
     * ONLINE mode: also register this room on the relay server so players on other networks can join
     * with the same 4-digit code. Returns false if the code is already used on the relay.
     */
    suspend fun attachRelay(relayUrl: String): Boolean {
        val sc = scope ?: return false
        val r = RelayHost(
            baseUrl = relayUrl, code = roomCode, scope = sc,
            onOpen = { id -> relayConns[id] = Conn { text -> relay?.send(id, text) } },
            onText = { id, text -> relayConns[id]?.let { onClientText(it, text) } },
            onClose = { id -> relayConns.remove(id)?.let { onConnClosed(it) } },
            onLost = { relayConns.clear() }
        )
        val ok = try { r.connect() } catch (e: Exception) { r.close(); throw e }
        if (!ok) { r.close(); return false }
        relay = r
        return true
    }

    @Synchronized
    fun stop() {
        try { relay?.close() } catch (_: Exception) {}
        relay = null
        relayConns.clear()
        try { engine?.stop(gracePeriodMillis = 300, timeoutMillis = 1000) } catch (_: Exception) {}
        engine = null
        scope?.cancel()
        scope = null
        sessions.clear()
    }

    // ------------------------------------------------------------------ networking helpers

    private fun detectHostIp(): String? = try {
        val found = ArrayList<Pair<String, String>>()
        for (iface in NetworkInterface.getNetworkInterfaces()) {
            if (!iface.isUp || iface.isLoopback) continue
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && addr.isSiteLocalAddress) {
                    found.add(iface.name.lowercase() to (addr.hostAddress ?: continue))
                }
            }
        }
        val hotspotNames = listOf("ap", "swlan", "softap", "wlan")
        found.firstOrNull { (n, _) -> hotspotNames.any { n.startsWith(it) } }?.second
            ?: found.firstOrNull()?.second
    } catch (_: Exception) { null }

    private fun broadcastTargets(): List<InetAddress> {
        val out = ArrayList<InetAddress>()
        try {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) ia.broadcast?.let { out.add(it) }
            }
        } catch (_: Exception) {}
        try { out.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
        return out
    }

    private suspend fun discoveryLoop() {
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply { broadcast = true }
            while (currentCoroutineContext().isActive) {
                try {
                    val packet = UdpDiscoveryPacket(
                        hostIp = hostIp, port = WS_PORT, roomCode = roomCode,
                        roomName = roomName, playerCount = game.playerCount()
                    )
                    val bytes = PacketJson.json.encodeToString(packet).toByteArray(Charsets.UTF_8)
                    for (t in broadcastTargets()) {
                        try { socket.send(DatagramPacket(bytes, bytes.size, t, DISCOVERY_PORT)) } catch (_: Exception) {}
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                delay(1000L)
            }
        } finally { socket?.close() }
    }

    private suspend fun sendOut(o: Out) {
        val text = try { PacketJson.json.encodeToString<ServerPacket>(o.packet) } catch (_: Exception) { return }
        val to = o.to
        val pk = o.packet
        if (pk is ServerPacket.HitResult) {
            Log.i("TagZoneHit", "shooter=${pk.shooterId} hit=${pk.hit} miss=${"%.2f".format(pk.missMeters)}m " +
                "R=${"%.2f".format(pk.radius)}m dist=${"%.1f".format(pk.distance)}m")
        }
        if (to == null) {
            for ((id, s) in sessions.entries.toList()) safeSend(id, s, text)
        } else {
            val s = sessions[to] ?: return
            safeSend(to, s, text)
        }
    }

    private suspend fun safeSend(id: String, s: Conn, text: String) {
        try { s.sender(text) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (sessions[id] === s) sessions.remove(id) }
    }

    private suspend fun sendAll(list: List<Out>) { for (o in list) sendOut(o) }

    private suspend fun broadcastSync() {
        if (sessions.isEmpty()) return
        sendOut(Out(null, game.snapshot()))
    }

    // ------------------------------------------------------------------ connection handling

    private suspend fun handleSession(session: DefaultWebSocketServerSession) {
        val conn = Conn { text -> session.send(Frame.Text(text)) }
        try {
            for (frame in session.incoming) {
                if (frame !is Frame.Text) continue
                onClientText(conn, frame.readText())
            }
        } catch (_: CancellationException) {
        } catch (_: Exception) {
        } finally {
            withContext(NonCancellable) { onConnClosed(conn) }
        }
    }

    /** One text frame from a phone (local socket or relay). */
    private suspend fun onClientText(conn: Conn, text: String) {
        val packet = try {
            PacketJson.json.decodeFromString<ClientPacket>(text)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { return }
        try {
            if (packet is ClientPacket.JoinLobby) {
                val r = game.join(packet)
                if (r.accepted) {
                    sessions[packet.playerId] = conn
                    conn.boundId = packet.playerId
                    broadcastSync()
                } else {
                    val reply = PacketJson.json.encodeToString<ServerPacket>(ServerPacket.Rejected(r.reason ?: "Rejected"))
                    try { conn.sender(reply) } catch (_: Exception) {}
                }
            } else {
                val id = conn.boundId
                if (id != null) sendAll(game.handle(id, packet))
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    }

    private suspend fun onConnClosed(conn: Conn) {
        val id = conn.boundId ?: return
        if (sessions[id] !== conn) return // already replaced by a reconnect
        sessions.remove(id)
        sendAll(game.onDisconnected(id))
    }
}
