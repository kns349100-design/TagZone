package com.tacticalbr.game.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object TZ {
    val Bg = Color(0xFF0B0F14)
    val Panel = Color(0xFF151B23)
    val PanelHi = Color(0xFF1E2631)
    val Orange = Color(0xFFFF6B1A)
    val Green = Color(0xFF2ECC71)
    val Red = Color(0xFFFF3B4A)
    val Blue = Color(0xFF3B82F6)
    val Yellow = Color(0xFFFFD23F)
    val Cyan = Color(0xFF38BDF8)
    val Text = Color(0xFFF2F5F9)
    val Dim = Color(0xFF8A94A3)
    fun team(t: com.tacticalbr.game.model.Team) = if (t == com.tacticalbr.game.model.Team.RED) Red else Blue
}

@Composable
fun TagZoneTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = TZ.Orange, onPrimary = Color.Black,
            background = TZ.Bg, surface = TZ.Panel,
            onBackground = TZ.Text, onSurface = TZ.Text, error = TZ.Red
        ),
        content = content
    )
}

/** Pill button used on Home / Lobby / Result. */
@Composable
fun TzButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = TZ.Orange,
    filled: Boolean = true,
    enabled: Boolean = true,
    height: Dp = 52.dp
) {
    val c = if (enabled) color else TZ.Dim
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .height(height)
            .clip(shape)
            .then(if (filled) Modifier.background(c) else Modifier.border(2.dp, c, shape))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text, color = if (filled) Color.Black else c,
            fontWeight = FontWeight.Black, fontSize = 16.sp, letterSpacing = 1.sp
        )
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(TZ.Panel)
            .border(1.dp, TZ.PanelHi, RoundedCornerShape(16.dp))
            .padding(12.dp)
    ) { content() }
}

@Composable
fun Avatar(initial: String, color: Color, size: Dp = 40.dp, ring: Boolean = true) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.18f))
            .then(if (ring) Modifier.border(2.dp, color, CircleShape) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        Text(initial.take(1).uppercase(), color = color, fontWeight = FontWeight.Black, fontSize = (size.value * 0.42f).sp)
    }
}

/** Simple side-view rifle silhouette; [long] = sniper-ish. */
@Composable
fun GunIcon(modifier: Modifier = Modifier, color: Color = Color.White, long: Boolean = false) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val bodyH = h * 0.22f
        val y = h * 0.38f
        val barrelEnd = if (long) w else w * 0.92f
        drawRoundRect(color, Offset(w * 0.22f, y), Size(w * 0.52f, bodyH), CornerRadius(4f, 4f))      // receiver
        drawRoundRect(color, Offset(w * 0.72f, y + bodyH * 0.25f), Size(barrelEnd - w * 0.72f, bodyH * 0.35f), CornerRadius(2f, 2f)) // barrel
        drawRoundRect(color, Offset(w * 0.02f, y - bodyH * 0.1f), Size(w * 0.22f, bodyH * 1.2f), CornerRadius(6f, 6f)) // stock
        drawRoundRect(color, Offset(w * 0.40f, y + bodyH), Size(w * 0.09f, h * 0.30f), CornerRadius(3f, 3f))          // mag
        drawRoundRect(color, Offset(w * 0.58f, y + bodyH), Size(w * 0.06f, h * 0.20f), CornerRadius(3f, 3f))          // grip
    }
}
