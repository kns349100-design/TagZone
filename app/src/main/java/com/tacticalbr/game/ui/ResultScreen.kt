package com.tacticalbr.game.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tacticalbr.game.model.GameMode
import com.tacticalbr.game.model.Player
import com.tacticalbr.game.model.Team
import com.tacticalbr.game.viewmodel.GameViewModel
import com.tacticalbr.game.viewmodel.ResultKind

@Composable
fun ResultScreen(vm: GameViewModel) {
    val gs by vm.gameState.collectAsStateWithLifecycle()
    val me by vm.me.collectAsStateWithLifecycle()
    val isHost by vm.isHost.collectAsStateWithLifecycle()
    val result by vm.result.collectAsStateWithLifecycle()
    val xpGain by vm.xpGain.collectAsStateWithLifecycle()
    val players = gs?.players.orEmpty().filter { !it.isDummy }
    val cfg = gs?.config
    val brSolo = cfg?.mode == GameMode.BATTLE_ROYALE && cfg.brSolo
    val br = cfg?.mode == GameMode.BATTLE_ROYALE

    val title = when (result) {
        ResultKind.WIN -> "VICTORY"
        ResultKind.LOSE -> "DEFEAT"
        ResultKind.DRAW -> "DRAW"
        ResultKind.HOST_LEFT -> "HOST LEFT"
    }
    val titleColor = when (result) {
        ResultKind.WIN -> TZ.Green
        ResultKind.LOSE -> TZ.Red
        ResultKind.DRAW, ResultKind.HOST_LEFT -> TZ.Yellow
    }
    val squads = if (brSolo) players.size else players.map { it.team }.distinct().size
    val subtitle = when {
        result == ResultKind.HOST_LEFT -> "Host ne room band kar diya - match yahin khatam"
        br && (me?.placement ?: 0) > 0 -> "Placement #${me?.placement} / $squads ${if (brSolo) "players" else "squads"}"
        gs?.winnerId != null -> "${players.firstOrNull { it.id == gs?.winnerId }?.name ?: "?"} jeet gaya"
        gs?.winnerTeam != null -> "TEAM ${gs?.winnerTeam?.name} jeet gayi"
        else -> "Dono taraf koi nahi bacha"
    }

    Row(
        Modifier.fillMaxSize().background(TZ.Bg).padding(24.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.width(260.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, color = titleColor, fontSize = 46.sp, fontWeight = FontWeight.Black)
            Text(subtitle, color = TZ.Dim, fontSize = 14.sp)
            Text("Your kills: ${me?.kills ?: 0}", color = TZ.Orange, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            if (xpGain > 0) Text("+$xpGain XP", color = TZ.Cyan, fontSize = 16.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(8.dp))
            if (isHost && result != ResultKind.HOST_LEFT) {
                TzButton("REMATCH (LOBBY)", { vm.rematch() }, Modifier.fillMaxWidth(), color = TZ.Green)
            }
            TzButton("HOME", { vm.leaveRoom() }, Modifier.fillMaxWidth(), filled = false)
            if (!isHost && result != ResultKind.HOST_LEFT) {
                Text("Host rematch shuru kare to lobby wapas khulegi", color = TZ.Dim, fontSize = 11.sp)
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (brSolo) {
                Scoreboard("PLAYERS", TZ.Orange, players.sortedWith(compareBy<Player>({ if (it.placement == 0) 99 else it.placement }, { -it.kills })), br)
            } else {
                Scoreboard("TEAM RED", TZ.team(Team.RED), players.filter { it.team == Team.RED }.sortedByDescending { it.kills }, br)
                Scoreboard("TEAM BLUE", TZ.team(Team.BLUE), players.filter { it.team == Team.BLUE }.sortedByDescending { it.kills }, br)
            }
        }
    }
}

/** Kills / deaths / damage per player (+ placement in Battle Royale). */
@Composable
private fun Scoreboard(title: String, color: Color, list: List<Player>, showPlacement: Boolean) {
    Panel(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = color, fontWeight = FontWeight.Black, fontSize = 13.sp, modifier = Modifier.weight(1f))
                if (showPlacement) Text("PLACE", color = TZ.Dim, fontSize = 9.sp, modifier = Modifier.width(52.dp))
                Text("KILLS", color = TZ.Dim, fontSize = 9.sp, modifier = Modifier.width(48.dp))
                Text("DEATHS", color = TZ.Dim, fontSize = 9.sp, modifier = Modifier.width(52.dp))
                Text("DAMAGE", color = TZ.Dim, fontSize = 9.sp, modifier = Modifier.width(56.dp))
            }
            list.forEach { p ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(p.name, color = TZ.Text, modifier = Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 1)
                    if (showPlacement) Text(if (p.placement > 0) "#${p.placement}" else "-", color = TZ.Yellow, modifier = Modifier.width(52.dp), fontWeight = FontWeight.Black)
                    Text("${p.kills}", color = TZ.Orange, modifier = Modifier.width(48.dp), fontWeight = FontWeight.Bold)
                    Text("${p.deaths}", color = Color(0xFFB0B8C4), modifier = Modifier.width(52.dp))
                    Text("${p.damageDealt}", color = TZ.Cyan, modifier = Modifier.width(56.dp))
                }
            }
            if (list.isEmpty()) Text("-", color = TZ.Dim)
        }
    }
}
