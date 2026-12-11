package com.tacticalbr.game.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tacticalbr.game.engine.GroundLootItem
import com.tacticalbr.game.engine.SafeZonePhase
import com.tacticalbr.game.model.WeaponType
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun TacticalRadarMap(
    playerLat: Double,
    playerLon: Double,
    playerHeadingDeg: Float,
    enemies: List<Pair<Double, Double>>,
    lootItems: List<GroundLootItem>,
    currentZone: SafeZonePhase?,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(135.dp)
            .clip(CircleShape)
            .background(Color(0xCC0D131A))
            .border(2.dp, Color(0xFF38BDF8), CircleShape)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val scale = size.width / 300f // 150m radius view

            // Grid rings
            drawCircle(Color(0x3338BDF8), radius = size.width * 0.25f, center = Offset(cx, cy), style = Stroke(1f))
            drawCircle(Color(0x3338BDF8), radius = size.width * 0.45f, center = Offset(cx, cy), style = Stroke(1f))

            // Safe Zone Circle
            currentZone?.let { z ->
                val dy = ((z.centerLat - playerLat) * 111320.0).toFloat() * scale
                val dx = ((z.centerLon - playerLon) * 111320.0 * cos(Math.toRadians(playerLat))).toFloat() * scale
                drawCircle(
                    color = Color(0x5522C55E),
                    radius = z.radiusMeters * scale,
                    center = Offset(cx + dx, cy - dy),
                    style = Stroke(width = 3f)
                )
            }

            // Loot dots
            lootItems.filter { !it.pickedUp }.forEach { item ->
                val dy = ((item.lat - playerLat) * 111320.0).toFloat() * scale
                val dx = ((item.lon - playerLon) * 111320.0 * cos(Math.toRadians(playerLat))).toFloat() * scale
                drawCircle(Color(0xFFFACC15), radius = 3f, center = Offset(cx + dx, cy - dy))
            }

            // Enemy markers
            enemies.forEach { (eLat, eLon) ->
                val dy = ((eLat - playerLat) * 111320.0).toFloat() * scale
                val dx = ((eLon - playerLon) * 111320.0 * cos(Math.toRadians(playerLat))).toFloat() * scale
                drawCircle(Color(0xFFEF4444), radius = 5f, center = Offset(cx + dx, cy - dy))
            }

            // Player directional arrow
            val rad = Math.toRadians(playerHeadingDeg.toDouble())
            val tip = Offset(cx + (sin(rad) * 12f).toFloat(), cy - (cos(rad) * 12f).toFloat())
            drawLine(Color.White, Offset(cx, cy), tip, strokeWidth = 3f)
            drawCircle(Color(0xFF38BDF8), radius = 5f, center = Offset(cx, cy))
        }
    }
}

@Composable
fun WeaponSelectorBar(
    selectedWeapon: WeaponType,
    onSelectWeapon: (WeaponType) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xAA0B0F17), RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(WeaponType.entries) { weapon ->
            val isSelected = weapon == selectedWeapon
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .width(84.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (isSelected) Color(0xFF1E3A8A) else Color(0xFF161E2E))
                    .border(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) Color(0xFFF59E0B) else Color(0xFF334155),
                        shape = RoundedCornerShape(8.dp)
                    )
                    .clickable { onSelectWeapon(weapon) }
                    .padding(6.dp)
            ) {
                Image(
                    painter = painterResource(id = weapon.thumbImageRes),
                    contentDescription = weapon.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.height(34.dp).fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = weapon.displayName,
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text(
                    text = "DMG ${weapon.baseDamage}",
                    color = Color(0xFFFBBF24),
                    fontSize = 9.sp
                )
            }
        }
    }
}

@Composable
fun ActiveWeaponHud(
    weapon: WeaponType,
    currentAmmo: Int,
    reserveAmmo: Int,
    isReloading: Boolean,
    showMuzzleFlash: Boolean,
    lastHitDamage: Int?,
    onFire: () -> Unit,
    onReload: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Selected Gun HD Preview + Muzzle Flash + Ammo Counter
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .background(Color(0xBB0F172A), RoundedCornerShape(14.dp))
                .border(1.dp, Color(0xFF334155), RoundedCornerShape(14.dp))
                .padding(10.dp)
        ) {
            Box(contentAlignment = Alignment.CenterEnd) {
                Image(
                    painter = painterResource(id = weapon.hdImageRes),
                    contentDescription = weapon.displayName,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.width(120.dp).height(52.dp)
                )
                AnimatedVisibility(visible = showMuzzleFlash, enter = fadeIn(), exit = fadeOut()) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .background(Color(0xEEFB923C), CircleShape)
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(weapon.displayName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    text = if (isReloading) "RELOADING..." else "$currentAmmo / $reserveAmmo",
                    color = if (currentAmmo == 0) Color(0xFFEF4444) else Color(0xFF38BDF8),
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 16.sp
                )
                lastHitDamage?.let { dmg ->
                    Text("HIT -$dmg HP", color = Color(0xFFEF4444), fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
        }

        // Reload & Fire Buttons
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onReload,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF334155)),
                shape = CircleShape,
                modifier = Modifier.size(56.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("R", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            }
            Button(
                onClick = onFire,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                shape = CircleShape,
                modifier = Modifier.size(76.dp),
                contentPadding = PaddingValues(0.dp)
            ) {
                Text("FIRE", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
            }
        }
    }
}
