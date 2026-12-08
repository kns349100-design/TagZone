package com.tacticalbr.game.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

const val XP_PER_KILL = 10
const val XP_PER_WIN = 50
const val XP_PER_MATCH = 5
const val XP_PER_LEVEL = 100

fun levelOf(xp: Int): Int = xp / XP_PER_LEVEL + 1
fun levelProgress(xp: Int): Float = (xp % XP_PER_LEVEL) / XP_PER_LEVEL.toFloat()

/** Persistent settings + profile (SharedPreferences) exposed as StateFlows. */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("tagzone_prefs", Context.MODE_PRIVATE)

    private val _name = MutableStateFlow(sp.getString(K_NAME, "Player") ?: "Player")
    val name: StateFlow<String> = _name.asStateFlow()
    private val _volume = MutableStateFlow(sp.getFloat(K_VOLUME, 1f))
    val volume: StateFlow<Float> = _volume.asStateFlow()
    private val _haptics = MutableStateFlow(sp.getBoolean(K_HAPTICS, true))
    val haptics: StateFlow<Boolean> = _haptics.asStateFlow()
    private val _debugHud = MutableStateFlow(sp.getBoolean(K_DEBUG, false))
    val debugHud: StateFlow<Boolean> = _debugHud.asStateFlow()
    private val _safetyAccepted = MutableStateFlow(sp.getBoolean(K_SAFETY, false))
    val safetyAccepted: StateFlow<Boolean> = _safetyAccepted.asStateFlow()
    private val _online = MutableStateFlow(sp.getBoolean(K_ONLINE, false))
    /** Home toggle: rooms are created / joined through the internet relay instead of the local Wi-Fi. */
    val online: StateFlow<Boolean> = _online.asStateFlow()
    private val _relayUrl = MutableStateFlow(sp.getString(K_RELAY, DEFAULT_RELAY) ?: DEFAULT_RELAY)
    val relayUrl: StateFlow<String> = _relayUrl.asStateFlow()
    private val _remoteHold = MutableStateFlow(sp.getBoolean(K_REMOTE, true))
    /** true = TV-remote hold (top edge is the barrel), false = camera side is the barrel. */
    val remoteHold: StateFlow<Boolean> = _remoteHold.asStateFlow()
    private val _xp = MutableStateFlow(sp.getInt(K_XP, 0))
    val xp: StateFlow<Int> = _xp.asStateFlow()
    private val _matches = MutableStateFlow(sp.getInt(K_MATCHES, 0))
    val matches: StateFlow<Int> = _matches.asStateFlow()
    private val _wins = MutableStateFlow(sp.getInt(K_WINS, 0))
    val wins: StateFlow<Int> = _wins.asStateFlow()
    private val _kills = MutableStateFlow(sp.getInt(K_KILLS, 0))
    val kills: StateFlow<Int> = _kills.asStateFlow()

    fun setName(v: String) { _name.value = v; sp.edit().putString(K_NAME, v).apply() }
    fun setVolume(v: Float) { val c = v.coerceIn(0f, 1f); _volume.value = c; sp.edit().putFloat(K_VOLUME, c).apply() }
    fun setHaptics(v: Boolean) { _haptics.value = v; sp.edit().putBoolean(K_HAPTICS, v).apply() }
    fun setDebugHud(v: Boolean) { _debugHud.value = v; sp.edit().putBoolean(K_DEBUG, v).apply() }
    fun setOnline(v: Boolean) { _online.value = v; sp.edit().putBoolean(K_ONLINE, v).apply() }
    fun setRelayUrl(v: String) { val c = v.trim().trimEnd('/'); _relayUrl.value = c; sp.edit().putString(K_RELAY, c).apply() }
    fun setRemoteHold(v: Boolean) { _remoteHold.value = v; sp.edit().putBoolean(K_REMOTE, v).apply() }
    fun acceptSafety() { _safetyAccepted.value = true; sp.edit().putBoolean(K_SAFETY, true).apply() }

    /** +10 XP per kill, +50 per win, +5 per match. Returns the XP gained. */
    fun recordMatch(kills: Int, won: Boolean): Int {
        val gained = kills * XP_PER_KILL + (if (won) XP_PER_WIN else 0) + XP_PER_MATCH
        _xp.value += gained
        _matches.value += 1
        if (won) _wins.value += 1
        _kills.value += kills
        sp.edit()
            .putInt(K_XP, _xp.value).putInt(K_MATCHES, _matches.value)
            .putInt(K_WINS, _wins.value).putInt(K_KILLS, _kills.value)
            .apply()
        return gained
    }

    private companion object {
        const val K_ONLINE = "online"
        const val K_RELAY = "relay_url"
        const val K_REMOTE = "remote_hold"
        /** Put your deployed relay here (see relay/README) so players do not have to type it. */
        const val DEFAULT_RELAY = ""
        const val K_NAME = "name"
        const val K_VOLUME = "volume"
        const val K_HAPTICS = "haptics"
        const val K_DEBUG = "debug_hud"
        const val K_SAFETY = "safety_ok"
        const val K_XP = "xp"
        const val K_MATCHES = "matches"
        const val K_WINS = "wins"
        const val K_KILLS = "kills"
    }
}
