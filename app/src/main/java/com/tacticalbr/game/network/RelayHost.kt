package com.tacticalbr.game.network

import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Host side of the ONLINE mode: keeps one outgoing WebSocket to the relay server and exposes every
 * remote player as a connection id. The game itself still runs on this phone ([ServerEngine]).
 *
 * relay -> host: {"from":"c1","ev":"open"|"close"}  or  {"from":"c1","d":"<payload>"}
 * host -> relay: {"to":"c1"|"*","d":"<payload>"}
 */
class RelayHost(
    private val baseUrl: String,
    private val code: String,
    private val scope: CoroutineScope,
    private val onOpen: (connId: String) -> Unit,
    private val onText: suspend (connId: String, text: String) -> Unit,
    private val onClose: suspend (connId: String) -> Unit,
    private val onLost: () -> Unit
) {
    private val http = HttpClient(OkHttp) {
        install(WebSockets)
        engine {
            config {
                pingInterval(15, TimeUnit.SECONDS)
                connectTimeout(8, TimeUnit.SECONDS)
            }
        }
    }

    @Volatile private var session: WebSocketSession? = null
    private val ready = CompletableDeferred<Boolean>()
    private var job: Job? = null

    /** true = room registered on the relay, false = code already used. Throws if the relay is unreachable. */
    suspend fun connect(): Boolean {
        job = scope.launch {
            try {
                http.webSocket(urlString = "${baseUrl.trimEnd('/')}/host?code=$code") {
                    session = this
                    for (frame in incoming) {
                        if (frame is Frame.Text) handle(frame.readText())
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "relay error: ${e.message}")
                if (!ready.isCompleted) ready.completeExceptionally(e)
            } finally {
                session = null
                if (!ready.isCompleted) ready.complete(false)   // closed before "ready" = code in use
                else onLost()
            }
        }
        val ok = withTimeoutOrNull(10_000L) { ready.await() }
            ?: throw IllegalStateException("Online server jawab nahi de raha")
        return ok
    }

    private suspend fun handle(text: String) {
        val o = try { JSONObject(text) } catch (_: Exception) { return }
        val from = o.optString("from", "")
        when (o.optString("ev", "")) {
            "ready" -> { ready.complete(true); return }
            "open" -> { onOpen(from); return }
            "close" -> { onClose(from); return }
        }
        if (from.isNotEmpty() && o.has("d")) onText(from, o.getString("d"))
    }

    suspend fun send(connId: String, data: String) {
        val s = session ?: return
        val o = JSONObject().put("to", connId).put("d", data)
        s.send(Frame.Text(o.toString()))
    }

    fun close() {
        job?.cancel()
        session = null
        http.close()
    }

    private companion object { const val TAG = "RelayHost" }
}
