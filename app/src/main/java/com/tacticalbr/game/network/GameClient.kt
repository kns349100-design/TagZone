package com.tacticalbr.game.network

import android.util.Log
import com.tacticalbr.game.model.ClientPacket
import com.tacticalbr.game.model.PacketJson
import com.tacticalbr.game.model.ServerPacket
import com.tacticalbr.game.model.UdpDiscoveryPacket
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

class GameClient(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) {

    companion object {
        private const val TAG = "GameClient"
        private const val DISCOVERY_PORT = 8888
        private const val ROOM_TTL_MS = 4_000L
        private const val SOCKET_POLL_MS = 500
        private const val WS_PATH = "/game"          // server route ke hisaab se change karo
        private const val MAX_RECONNECT_ATTEMPTS = 8
        private const val FIRST_CONNECT_TIMEOUT_MS = 8_000L
        private const val RELAY_HOST_LEFT = 4001
        private const val RELAY_NO_ROOM = 4004
        private const val RELAY_FULL = 4013
    }

    // ---------------- Codec (PacketJson adapter — yahin adjust karo) ----------------

    private fun decodeServer(text: String): ServerPacket? =
        runCatching { PacketJson.json.decodeFromString<ServerPacket>(text) }
            .onFailure { Log.w(TAG, "Bad ServerPacket: ${it.message}") }
            .getOrNull()

    private fun encodeClient(packet: ClientPacket): String =
        PacketJson.json.encodeToString(packet)

    private fun decodeDiscovery(text: String): UdpDiscoveryPacket? =
        runCatching { PacketJson.json.decodeFromString<UdpDiscoveryPacket>(text) }.getOrNull()

    // ---------------- UDP discovery ----------------

    private val _discoveredRooms = MutableStateFlow<List<UdpDiscoveryPacket>>(emptyList())
    val discoveredRooms: StateFlow<List<UdpDiscoveryPacket>> = _discoveredRooms.asStateFlow()

    private var discoveryJob: Job? = null
    @Volatile private var discoverySocket: DatagramSocket? = null

    private class Seen(val packet: UdpDiscoveryPacket, val at: Long)

    fun startDiscovery() {
        if (discoveryJob?.isActive == true) return
        discoveryJob = scope.launch(Dispatchers.IO) {
            val rooms = LinkedHashMap<String, Seen>() // key = sender IP
            val socket = try {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = SOCKET_POLL_MS
                    bind(InetSocketAddress(DISCOVERY_PORT))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Discovery bind failed", e)
                return@launch
            }
            discoverySocket = socket
            val buf = ByteArray(2048)
            try {
                while (isActive) {
                    var changed = false
                    try {
                        val dp = DatagramPacket(buf, buf.size)
                        socket.receive(dp)
                        val text = String(dp.data, 0, dp.length, Charsets.UTF_8)
                        decodeDiscovery(text)?.let {
                            rooms[dp.address.hostAddress ?: return@let] =
                                Seen(it, System.currentTimeMillis())
                            changed = true
                        }
                    } catch (_: SocketTimeoutException) {
                        // poll tick — sirf pruning ke liye
                    }
                    val now = System.currentTimeMillis()
                    if (rooms.values.removeAll { now - it.at > ROOM_TTL_MS }) changed = true
                    if (changed) _discoveredRooms.value = rooms.values.map { it.packet }
                }
            } catch (e: Exception) {
                if (isActive) Log.e(TAG, "Discovery error", e)
            } finally {
                socket.close()
                discoverySocket = null
                _discoveredRooms.value = emptyList()
            }
        }
    }

    fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        discoverySocket?.close() // receive() turant unblock
        discoverySocket = null
        _discoveredRooms.value = emptyList()
    }

    // ---------------- WebSocket ----------------

    private val http = HttpClient(OkHttp) {
        install(WebSockets)
        engine {
            config {
                pingInterval(5, TimeUnit.SECONDS) // dead connection jaldi detect hoga
                connectTimeout(5, TimeUnit.SECONDS)
                retryOnConnectionFailure(true)
            }
        }
    }

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _incomingEvents = MutableSharedFlow<ServerPacket>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    /** GameStateSync, HitConfirmed, DamageTaken, PlayerKnocked, PlayerRevived, PingAlert, KillFeedEvent */
    val incomingEvents: SharedFlow<ServerPacket> = _incomingEvents.asSharedFlow()

    private val _connectionLost = MutableSharedFlow<Unit>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Fires when every reconnect attempt failed (the host is gone). Not fired by [disconnect]. */
    val connectionLost: SharedFlow<Unit> = _connectionLost.asSharedFlow()

    private var connectionJob: Job? = null
    @Volatile private var session: WebSocketSession? = null

    /**
     * Connect karta hai aur pehli successful connection tak suspend rehta hai.
     * Uske baad drop hone par background me auto-reconnect (backoff) + joinPacket dobara bhejta hai.
     * Timeout/fail par IllegalStateException throw karta hai.
     */
    @Volatile private var terminalCode = 0

    suspend fun connect(
        hostIp: String,
        port: Int = 8080,
        joinPacket: ClientPacket.JoinLobby,
        /** ONLINE mode: full wss://relay/join?code=1234 url. When set, hostIp/port are ignored. */
        url: String? = null
    ) {
        disconnect()
        terminalCode = 0
        connectionJob = scope.launch(Dispatchers.IO) {
            var attempt = 0
            var terminal = false
            // Via the relay the socket opens even for a missing room, so "connected" = first server packet.
            val markOnFirstFrame = url != null
            val block: suspend DefaultClientWebSocketSession.() -> Unit = {
                session = this
                send(Frame.Text(encodeClient(joinPacket)))
                if (!markOnFirstFrame) _isConnected.value = true
                attempt = 0
                for (frame in incoming) {
                    if (frame is Frame.Text) {
                        if (markOnFirstFrame && !_isConnected.value) _isConnected.value = true
                        decodeServer(frame.readText())?.let { _incomingEvents.tryEmit(it) }
                    }
                }
                val cr = closeReason.await()
                val code = cr?.code?.toInt() ?: 0
                if (code == RELAY_HOST_LEFT || code == RELAY_NO_ROOM || code == RELAY_FULL) {
                    terminalCode = code
                    terminal = true
                }
            }
            while (isActive && attempt <= MAX_RECONNECT_ATTEMPTS) {
                try {
                    if (url != null) http.webSocket(urlString = url, block = block)
                    else http.webSocket(host = hostIp, port = port, path = WS_PATH, block = block)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "WS error: ${e.message}")
                } finally {
                    session = null
                    _isConnected.value = false
                }
                if (!isActive || terminal) break
                attempt++
                delay((500L * attempt).coerceAtMost(3_000L)) // 0.5s, 1s, 1.5s ... max 3s
            }
            if (isActive) _connectionLost.tryEmit(Unit)
        }

        try {
            withTimeout(FIRST_CONNECT_TIMEOUT_MS) {
                while (!_isConnected.value) {
                    if (terminalCode != 0) throw IllegalStateException(
                        when (terminalCode) {
                            RELAY_NO_ROOM -> "Room nahi mila (code galat ya host offline)"
                            RELAY_FULL -> "Room full"
                            else -> "Host left"
                        }
                    )
                    delay(50L)
                }
            }
        } catch (e: TimeoutCancellationException) {
            disconnect()
            throw IllegalStateException("Could not connect to ${url ?: "$hostIp:$port"}", e)
        }
    }

    suspend fun sendPacket(packet: ClientPacket) {
        val s = session ?: return
        try {
            s.send(Frame.Text(encodeClient(packet)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "sendPacket failed: ${e.message}") // reconnect loop sambhal lega
        }
    }

    fun disconnect() {
        connectionJob?.cancel()
        connectionJob = null
        session = null
        _isConnected.value = false
    }

    /** Activity/ViewModel destroy hone par call karo — client + scope poora band. */
    fun release() {
        stopDiscovery()
        disconnect()
        http.close()
        scope.cancel()
    }
}
