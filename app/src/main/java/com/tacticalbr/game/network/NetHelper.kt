package com.tacticalbr.game.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.NetworkInterface

enum class NetStatus { WIFI, HOTSPOT, NONE }

/** Tiny helpers that make "friends connect easily" possible without typing IPs. */
class NetHelper(context: Context) {

    private val app = context.applicationContext
    private val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager

    fun status(): NetStatus {
        val caps = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) return NetStatus.WIFI
        if (isHotspotOn()) return NetStatus.HOTSPOT
        return NetStatus.NONE
    }

    /** Hotspot is on when a hidden WifiManager flag says so, or an AP-like interface has a LAN IP. */
    private fun isHotspotOn(): Boolean {
        val byReflection = runCatching {
            val m = wifi.javaClass.getDeclaredMethod("isWifiApEnabled")
            m.isAccessible = true
            m.invoke(wifi) as Boolean
        }.getOrNull()
        if (byReflection == true) return true
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList().any { ni ->
                val n = ni.name.lowercase()
                ni.isUp && (n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap")) &&
                    ni.inetAddresses.toList().any { it is Inet4Address && it.isSiteLocalAddress }
            }
        }.getOrDefault(false)
    }

    /**
     * When you are connected to a friend's hotspot, the hotspot phone IS the gateway.
     * So "join by code" can still work even if UDP broadcasts are blocked.
     */
    @Suppress("DEPRECATION")
    fun gatewayIp(): String? = runCatching {
        val g = wifi.dhcpInfo?.gateway ?: 0
        if (g == 0) null
        else "${g and 0xFF}.${(g shr 8) and 0xFF}.${(g shr 16) and 0xFF}.${(g shr 24) and 0xFF}"
    }.getOrNull()
}
