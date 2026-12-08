package com.tacticalbr.game.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tacticalbr.game.model.Difficulty
import com.tacticalbr.game.viewmodel.GameViewModel

/** First-run safety notice. Must be accepted once ("I understand"); cannot be dismissed. */
@Composable
fun SafetyDialog(onAccept: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        containerColor = TZ.Panel,
        title = { Text("SAFETY FIRST", color = TZ.Yellow, fontWeight = FontWeight.Black) },
        text = {
            Column(Modifier.heightIn(max = 230.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. Sirf khule, safe area me khelo (park / ground) - sadak aur traffic se door.", color = TZ.Text, fontSize = 13.sp)
                Text("2. Phone ko un logo par point mat karo jo game me nahi hain.", color = TZ.Text, fontSize = 13.sp)
                Text("3. Gun ki tarah pakda hua phone dusron ko dara sakta hai - ajnabiyon ya police ke saamne mat khelo.", color = TZ.Text, fontSize = 13.sp)
                Text("4. Screen mat dekho jab chal rahe ho - gaddhe, patthar, gaadi se savdhaan.", color = TZ.Text, fontSize = 13.sp)
                Text("5. Ye sirf ek game hai: koi asli hathiyar ya laser nahi.", color = TZ.Dim, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = onAccept) { Text("I UNDERSTAND", color = TZ.Orange, fontWeight = FontWeight.Black) } }
    )
}

/** Name, sound volume, haptics, Debug HUD and the hit-difficulty explanation. */
@Composable
fun SettingsDialog(vm: GameViewModel, onDismiss: () -> Unit) {
    val name by vm.name.collectAsStateWithLifecycle()
    val volume by vm.volume.collectAsStateWithLifecycle()
    val haptics by vm.haptics.collectAsStateWithLifecycle()
    val debug by vm.debugHud.collectAsStateWithLifecycle()
    val remote by vm.remoteHold.collectAsStateWithLifecycle()
    val relay by vm.relayUrl.collectAsStateWithLifecycle()
    var text by remember { mutableStateOf(name) }
    var relayText by remember { mutableStateOf(relay) }

    Dialog(onDismissRequest = { vm.setRelayUrl(relayText); onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth(0.92f).heightIn(max = 330.dp)
                .clip(RoundedCornerShape(20.dp)).background(TZ.Panel).padding(18.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("SETTINGS", color = TZ.Text, fontWeight = FontWeight.Black, fontSize = 20.sp, modifier = Modifier.weight(1f))
                Text("CLOSE", color = TZ.Dim, fontSize = 12.sp, modifier = Modifier.clickable {
                    if (text.isNotBlank()) vm.setName(text.trim())
                    vm.setRelayUrl(relayText)
                    onDismiss()
                }.padding(8.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it.take(12) }, singleLine = true,
                    label = { Text("Your name") }, modifier = Modifier.weight(1f)
                )
                TzButton("SAVE", { if (text.isNotBlank()) vm.setName(text.trim()) }, height = 44.dp, enabled = text.isNotBlank())
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (remote) "Hold style: REMOTE (top edge = barrel)" else "Hold style: CAMERA (back = barrel)", color = TZ.Text, fontSize = 13.sp)
                    Text("Remote: phone TV remote ki tarah, upar ka kinara target ki taraf. Radar/aim galat lage to ye badlo.", color = TZ.Dim, fontSize = 11.sp)
                }
                Switch(checked = remote, onCheckedChange = { vm.setRemoteHold(it) })
            }
            OutlinedTextField(
                value = relayText, onValueChange = { relayText = it.trim() }, singleLine = true,
                label = { Text("Online server URL (wss://...)") }, modifier = Modifier.fillMaxWidth()
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Sound volume  ${(volume * 100).toInt()}%", color = TZ.Text, fontSize = 13.sp, modifier = Modifier.width(150.dp))
                Slider(value = volume, onValueChange = { vm.setVolume(it) }, valueRange = 0f..1f, modifier = Modifier.weight(1f))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Haptics (vibration)", color = TZ.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Switch(checked = haptics, onCheckedChange = { vm.setHaptics(it) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Debug HUD", color = TZ.Text, fontSize = 13.sp)
                    Text("Har shot ke baad HIT/MISS, miss distance, radius, door", color = TZ.Dim, fontSize = 11.sp)
                }
                Switch(checked = debug, onCheckedChange = { vm.setDebugHud(it) })
            }
            Spacer(Modifier.padding(top = 2.dp))
            Text("HIT DIFFICULTY (host lobby me chunta hai)", color = TZ.Orange, fontWeight = FontWeight.Black, fontSize = 12.sp)
            Text(
                "Har player ke aas-paas ek HIT CIRCLE hota hai. Shot tab lagta hai jab teer ki seedh se victim ki doori <= circle radius R.\n" +
                    "R = weapon radius x stance (chalte hue x1.3, scope x0.7) + 0.25 x (dono ke GPS error), 2m..12m ke beech.",
                color = TZ.Dim, fontSize = 11.sp
            )
            Difficulty.values().forEach { d ->
                Text("${d.displayName}: weapon radius x${d.rScale}", color = TZ.Text, fontSize = 12.sp)
            }
        }
    }
}
