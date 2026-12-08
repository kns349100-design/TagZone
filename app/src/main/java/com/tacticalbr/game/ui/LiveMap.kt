package com.tacticalbr.game.ui

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.tacticalbr.game.model.Player
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real map (OpenStreetMap tiles through Leaflet in a WebView) with every player's live position.
 * Needs internet only for the map tiles; without internet the dots still update on a dark canvas.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LiveMap(
    players: List<Player>,
    myId: String?,
    zoneLat: Double,
    zoneLng: Double,
    zoneRadiusM: Int,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    val json = remember(players, myId, zoneLat, zoneLng, zoneRadiusM) {
        buildMapJson(players, myId, zoneLat, zoneLng, zoneRadiusM)
    }
    val latest = remember { arrayOf("{}") }
    latest[0] = json

    val view = remember {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            setBackgroundColor(android.graphics.Color.parseColor("#0B0F14"))
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView?, url: String?) {
                    v?.evaluateJavascript("if(window.tz)tz.update(${latest[0]})", null)
                }
            }
            loadDataWithBaseURL("https://tagzone.local/", MAP_HTML, "text/html", "utf-8", null)
        }
    }
    AndroidView(
        factory = { view },
        modifier = modifier,
        update = { it.evaluateJavascript("if(window.tz)tz.update($json)", null) }
    )
    DisposableEffect(Unit) {
        onDispose { view.stopLoading(); view.destroy() }
    }
}

private fun buildMapJson(players: List<Player>, myId: String?, zLat: Double, zLng: Double, zR: Int): String {
    val arr = JSONArray()
    for (p in players) {
        if (p.isDummy || !p.hasFix) continue
        arr.put(
            JSONObject()
                .put("n", p.name).put("lat", p.lat).put("lng", p.lng)
                .put("team", p.team.name).put("me", p.id == myId).put("acc", p.accuracyM.toDouble())
        )
    }
    val o = JSONObject().put("players", arr)
    if (zLat != 0.0 || zLng != 0.0) o.put("zone", JSONObject().put("lat", zLat).put("lng", zLng).put("r", zR))
    return o.toString()
}

private const val MAP_HTML = """<!DOCTYPE html><html><head>
<meta name="viewport" content="width=device-width,initial-scale=1">
<link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"/>
<script src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"></script>
<style>
html,body,#m{height:100%;margin:0;background:#0b0f14}
.leaflet-container{background:#0b0f14}
.n{background:rgba(0,0,0,.6);border:0;color:#fff;font:bold 11px sans-serif;box-shadow:none}
#off{display:none;position:absolute;z-index:999;left:8px;right:8px;top:8px;color:#9aa4b2;font:12px sans-serif}
</style></head><body><div id="m"></div>
<div id="off">Map tiles ke liye internet chahiye. Players ki list PLAYERS tab me hai.</div>
<script>
if (typeof L === 'undefined') {
  document.getElementById('off').style.display = 'block';
  window.tz = { update: function () {} };
} else {
  var map = L.map('m').setView([20.5937, 78.9629], 4);
  L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {maxZoom: 19, attribution: '&copy; OpenStreetMap'}).addTo(map);
  var layer = L.layerGroup().addTo(map);
  var fitted = false;
  window.tz = {
    update: function (d) {
      layer.clearLayers();
      var pts = [];
      (d.players || []).forEach(function (p) {
        var col = p.team === 'RED' ? '#FF4D4D' : '#3B9CFF';
        if (p.acc > 0) L.circle([p.lat, p.lng], {radius: p.acc, color: col, weight: 1, fillOpacity: 0.08}).addTo(layer);
        var m = L.circleMarker([p.lat, p.lng], {radius: p.me ? 9 : 7, color: '#fff', weight: p.me ? 3 : 1, fillColor: col, fillOpacity: 1}).addTo(layer);
        m.bindTooltip(p.n, {permanent: true, direction: 'top', className: 'n', offset: [0, -6]});
        pts.push([p.lat, p.lng]);
      });
      if (d.zone) {
        L.circle([d.zone.lat, d.zone.lng], {radius: d.zone.r, color: '#38BDF8', weight: 2, fillOpacity: 0.05}).addTo(layer);
        pts.push([d.zone.lat, d.zone.lng]);
      }
      if (pts.length && !fitted) {
        map.fitBounds(L.latLngBounds(pts).pad(0.5), {maxZoom: 18});
        fitted = true;
      }
    }
  };
}
</script></body></html>"""
