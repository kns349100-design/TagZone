package com.tacticalbr.game

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var webView: WebView
    private lateinit var controller: TagZoneClientController
    private lateinit var jsBridge: TagZoneJsBridge

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val fineGranted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseGranted = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (fineGranted || coarseGranted) {
            controller.startSensorsAndGps()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        controller = TagZoneClientController(applicationContext, lifecycleScope)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    jsBridge.pushInitInfo()
                    jsBridge.pushStateToWebView()
                }
            }
        }

        jsBridge = TagZoneJsBridge(controller, webView)
        webView.addJavascriptInterface(jsBridge, "TagZoneNative")
        setContentView(webView)

        bindNativeStreamsToWebView()
        webView.loadUrl("file:///android_asset/index.html")
        ensureLocationPermissionsAndStart()
    }

    private fun bindNativeStreamsToWebView() {
        lifecycleScope.launch {
            controller.gameState.collectLatest {
                jsBridge.pushStateToWebView()
            }
        }
        lifecycleScope.launch {
            controller.lastHitResult.collectLatest { hit ->
                if (hit != null) jsBridge.pushHitResult(hit)
            }
        }
        lifecycleScope.launch {
            controller.azimuthDeg.collectLatest { az ->
                jsBridge.pushSensorTelemetry(
                    azimuth = az,
                    pitch = controller.pitchDeg.value,
                    ads = controller.adsActive.value
                )
            }
        }
        lifecycleScope.launch {
            controller.adsActive.collectLatest { ads ->
                jsBridge.pushSensorTelemetry(
                    azimuth = controller.azimuthDeg.value,
                    pitch = controller.pitchDeg.value,
                    ads = ads
                )
            }
        }
    }

    private fun ensureLocationPermissionsAndStart() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine == PackageManager.PERMISSION_GRANTED || coarse == PackageManager.PERMISSION_GRANTED) {
            controller.startSensorsAndGps()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                controller.activateAbility()
                webView.evaluateJavascript("window.onNativeHardwareBtn && window.onNativeHardwareBtn('VOL_PLUS');", null)
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                controller.sendPingMarker()
                webView.evaluateJavascript("window.onNativeHardwareBtn && window.onNativeHardwareBtn('VOL_MINUS');", null)
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        controller.shutdown()
    }
}
