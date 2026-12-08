package com.tacticalbr.game

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.tacticalbr.game.model.GameMode
import com.tacticalbr.game.model.Screen
import com.tacticalbr.game.ui.HomeScreen
import com.tacticalbr.game.ui.LobbyScreen
import com.tacticalbr.game.ui.MatchScreen
import com.tacticalbr.game.ui.ResultScreen
import com.tacticalbr.game.ui.SafetyDialog
import com.tacticalbr.game.ui.TZ
import com.tacticalbr.game.ui.TagZoneTheme
import com.tacticalbr.game.ui.TzButton
import com.tacticalbr.game.viewmodel.GameViewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: GameViewModel get() = (application as TagZoneApp).game

    private var locationGranted by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        locationGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        vm.onPermissionsChanged()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        locationGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        requestPermissions()

        // FLAG_KEEP_SCREEN_ON whenever we are in a room (always on during a match).
        lifecycleScope.launch {
            vm.screen.collect { s ->
                // Menus are landscape; the MATCH screen is PORTRAIT: the phone is held upright like a remote,
                // top edge = barrel. (configChanges is declared, so the Activity is not re-created.)
                requestedOrientation = if (s == Screen.MATCH) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                if (s == Screen.HOME) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        setContent {
            TagZoneTheme {
                val screen by vm.screen.collectAsStateWithLifecycle()
                val safetyOk by vm.safetyAccepted.collectAsStateWithLifecycle()
                BackHandler(enabled = screen != Screen.HOME) {
                    when (screen) {
                        Screen.LOBBY, Screen.RESULT -> vm.leaveRoom()
                        // no accidental exit mid-match, except in single-phone Training
                        Screen.MATCH -> if (vm.config.value.mode == GameMode.TRAINING) vm.leaveRoom()
                        else -> Unit
                    }
                }
                if (!locationGranted) {
                    PermissionGate(onRetry = { requestPermissions() }, onSettings = { openSettings() })
                } else when (screen) {
                    Screen.HOME -> HomeScreen(vm)
                    Screen.LOBBY -> LobbyScreen(vm)
                    Screen.MATCH -> MatchScreen(vm)
                    Screen.RESULT -> ResultScreen(vm)
                }
                // first-run safety notice: must be accepted once
                if (locationGranted && !safetyOk) SafetyDialog { vm.acceptSafety() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        locationGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        hideSystemBars()
        vm.onForeground()
    }

    override fun onPause() {
        vm.onBackground()
        super.onPause()
    }

    override fun onDestroy() {
        if (isFinishing) vm.leaveRoom()
        super.onDestroy()
    }

    /**
     * Volume keys never reach the system during a match:
     *   VOL+  -> ability,  VOL-  -> ping backup.
     * dispatchKeyEvent sees both ACTION_DOWN and ACTION_UP, so the volume HUD never shows.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if ((code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            vm.screen.value == Screen.MATCH
        ) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (code == KeyEvent.KEYCODE_VOLUME_UP) vm.input.ability() else vm.input.ping()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun requestPermissions() {
        val want = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.CAMERA
        )
        if (Build.VERSION.SDK_INT >= 33) want.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = want.filterNot { granted(it) }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }

    private fun openSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}

@Composable
private fun PermissionGate(onRetry: () -> Unit, onSettings: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(TZ.Bg).padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Location permission chahiye", color = TZ.Text, fontSize = 22.sp, fontWeight = FontWeight.Black)
        Text(
            "TAG ZONE tumhari GPS position se hit aur radar nikalta hai. Camera permission sirf muzzle-flash (torch) ke liye hai.",
            color = TZ.Dim, textAlign = TextAlign.Center
        )
        TzButton("GRANT PERMISSIONS", onRetry)
        TzButton("OPEN APP SETTINGS", onSettings, filled = false)
    }
}
