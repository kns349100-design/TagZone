# TAG ZONE

Real-life shooter for friends: **the phone is the gun** (camera side = barrel), the screen only shows
radar, health/armor, ammo, damage and ability. The host phone is the authoritative server over a Wi-Fi hotspot.

Kotlin 2.0.21 · Jetpack Compose (BOM 2024.10.01) · MVVM · Ktor 2.3.12 (WebSocket host) + OkHttp client ·
package `com.tacticalbr.game` · minSdk 26 · compileSdk 35 · Gradle 8.9

## Build (Windows)

```bat
gradlew.bat assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
gradlew.bat testDebugUnitTest
```
(or `gradle assembleDebug` if Gradle 8.9 is on PATH). Unit-test report:
`app\build\reports\tests\testDebugUnitTest\index.html`.

## How to hold it (remote style)
Hold the phone like a **TV remote**: screen up/towards you, the **top edge is the barrel**. The match screen is
almost black on purpose: tiny radar, HP, ammo, ability dot. Everything else is vibration + sound. Touch anywhere = fire,
phone flick down = reload, VOL+ = ability, VOL- = ping. (Settings -> Hold style switches to "camera side = barrel".)

## Connect
- **Wi-Fi / Hotspot**: one phone turns Hotspot ON -> **1 vs 1**, **2 vs 2** or **CUSTOM ROOM**; others join the hotspot -> JOIN WITH CODE.
- **Online (internet)**: deploy `relay/` once (see `relay/README.md`), put its `wss://` URL in Settings, choose ONLINE on Home; same 4-digit code works from anywhere.
- 1 vs 1 / 2 vs 2 auto-balance teams and start only when each team has exactly 1 / 2 players. CUSTOM = any team sizes: friends and enemies join with the code and pick a team.
- Lobby tabs: PLAYERS (GPS quality per player), **MAP** (real OpenStreetMap with everybody's live position), RULES.
- Single phone: Home -> **TRAINING**.

## Architecture

```
core/ServerEngine.kt   ALL rules (hit circle, bullets, ammo, abilities, modes, zone, loot, win). No sockets, no Android.
core/HitMath.kt        hit-circle maths, dead reckoning, damage falloff
core/Recoil.kt         recoil / spread model (server = authoritative, client = crosshair only)
core/ZonePlan.kt       battle-royale zone timeline        core/LootGen.kt  loot placement
core/GpsFilter.kt      accuracy-weighted Kalman-style GPS smoothing
network/LocalGameServer.kt  Ktor sockets + UDP discovery + 100 ms engine tick / 500 ms state sync
network/GameClient.kt       OkHttp WebSocket client (LAN or relay url), reconnect (30 s grace), "host gone" signal
network/RelayHost.kt        host side of ONLINE mode (outgoing socket to relay/)
relay/                      Node relay server + Dockerfile + render.yaml (deploy once, free)
viewmodel/GameViewModel.kt  application-scoped state, input routing, HUD events
input/InputProvider.kt      InputProvider + TouchInputProvider  (seam: fire/reload/ability/ping/aim trim)
hud/HudSink.kt              HudSink + ScreenHud                 (seam: everything shown to the player)
location/AimingProvider.kt  AimingProvider + SoftwareSensorAimingProvider (= hit circle), external-hit interface
```
Future gloves/goggles: implement `InputProvider` (emit `InputEvent`s) and `HudSink`; no game logic changes.

## Hit model (server side)

On FIRE the server takes shooter position S, azimuth theta (+ recoil/spread offset), victim V:
`d = haversine(S,V)`, `err = signed(bearing(S,V) - theta)`; `|err| >= 90` = miss; `miss = d*sin|err|`;
hit if `d <= range (x1.15 ADS)` and `miss <= R`.

`R = clamp(R_weapon * difficulty * stance + 0.25*(accShooter+accVictim), 2 m, 12 m)`
R_weapon: AK-47 5.0 · AWM 3.5 · M4A1 5.0 · MP40 6.0 · M1887 8.0 (range 15 m).
stance: moving x1.3, ADS x0.7, still x1.0. Difficulty: Easy x1.6 / Normal x1.0 / Hard x0.6.
Dead reckoning: position older than 1 s is extrapolated (speed+bearing) up to 3 s, older = not hittable.
Bullets fly: AK 80, AWM 150, M4A1 85, MP40 70, M1887 50 m/s; each enemy is tested when the bullet front reaches it,
against the ORIGINAL ray, with the victim position at that moment (so leading a moving target matters).
Aim assist: lowest `miss/R` among enemies reached in the same tick (tie = nearest). Teammates / non-ALIVE are never hit.
Damage: full to 50 % of range, linear to 60 % at max range; armor absorbs first; Kinetic Shield halves.
Every shot gives the shooter a `HitResult` (HIT/MISS, miss metres, R, distance); logged on the host (`adb logcat -s TagZoneHit`),
shown on screen with **Settings -> Debug HUD**.

## Modes
Elimination · Deathmatch (team 20 kills, no knock, respawn 5 s) · Battle Royale (zone 50..300 m, default 120; wait 60 s,
shrink 45 s to 60 %, 4 phases, 2/4/6/8 HP/s outside; solo or squads; placement) · Training (dummy 15 m ahead,
VOL- = place it again here, optional strafing).
Loot (BR default on, optional elsewhere): 12 points - medkit +40, armor +25, ammo +1 mag, weapon crate.
Stand within 4 m for 2 s; the server decides, exactly one player gets each item.

## Sounds - drop real WAV files here (same name, `.wav`/`.ogg`/`.mp3`) in `app/src/main/res/raw/`

| key | when |
|---|---|
| ak47_shot, m4a1_shot, awm_shot, m1887_shot, mp40_shot | firing (`WeaponType.soundKey`) |
| empty_click | empty mag / jammed |
| mag_reload | reload start |
| hit_confirm_ting | you hit someone |
| damage_impact | you got hit |
| heartbeat_loop | HP < 25 (loops) |
| voice_enemy_knocked / voice_teammate_revive | knock / revive voice |
| sonar_beep | ping, ability, Radar Pulse |
| zone_warning | every second outside the zone |
| loot_pickup | loot taken |
| countdown_beep | 3-2-1-GO |

Missing files fall back to generated tones. (The included WAVs are simple placeholders.)

## Tests

`gradlew.bat testDebugUnitTest` - `HitMathTest` (straight / edge / 1 cm miss / behind / beyond range / accuracy-inflated R /
dead reckoning / falloff / recoil / GPS filter), `ZonePlanTest` (shrink 60 %, next circle inside old, timeline, damage),
`EngineTest` (bullet travel, ammo + reload, fire-rate guard, ability cooldown, mock GPS, GPS glitch, Training dummy,
Deathmatch respawn, BR zone damage, **loot claim race**).

## Manual 2-phone test script
Open ground, hotspot on host, both GPS fixes <= 8 m (Lobby shows `GPS +-x m` per player). Settings -> Debug HUD ON (both). Mode Elimination, Normal.
1. **Calibration**: figure-8 card in Lobby; face a known landmark, HUD degrees should match (+-5 deg).
2. **Distance 10 / 20 / 30 m** (B stands still, A aims at B's chest, 5 shots each): expect mostly HIT at 10/20 m; at 30 m `R` ~ 6-8 m with GPS +-5 m so still HIT; toast shows `HIT x.x m / R y.y m`. Aim 10 deg off: MISS with miss distance.
3. **Bullet travel**: B walks sideways at ~1.5 m/s; shooting at B's current spot misses, aiming ahead hits.
4. **ADS**: hold barrel level ~0.5 s: "SCOPED" + tick; `R` in toast shrinks (x0.7), AWM/AK reaches ~15 % further.
5. **Reload**: empty the mag (ammo stops at 0, click) -> flick the phone down -> ring ~2 s -> mag refilled, `ammo | spare` correct. Flick while full = ignored.
6. **Revive**: A knocks B (screen red, vibration, fire disabled, radar on). A walks to <= 2 m, holds touch 4 s -> B back with 40 HP.
7. **Zone** (Mode Battle Royale, zone 60 m): after 60 s the ring shrinks 45 s; stand outside -> beep, haptic, `-2 HP/s`, red tint; edge distance on HUD.
8. **Loot** (loot ON): minimap squares; stand within 4 m for 2 s -> ring, pickup; only one phone gets it when both stand there.
9. **Host left**: host presses Back during a match -> the other phone shows Result "HOST LEFT".
10. **Mock GPS**: enable a mock-location app on one phone -> warning + host cannot start the match.

## Training checklist (one phone)
- [ ] Home -> TRAINING starts without a second phone (needs GPS fix).
- [ ] Orange diamond on the minimap = dummy, ~15 m ahead of where you aimed at start.
- [ ] Every shot prints `HIT/MISS m / R` (Debug HUD) and in logcat `TagZoneHit`.
- [ ] Walk 5 m closer/farther and re-shoot: miss distance scales with distance.
- [ ] Walk while shooting: `R` becomes x1.3 larger. Scope: x0.7.
- [ ] VOL- moves the dummy 15 m in front of you again; Lobby toggle `DUMMY: WALKS` makes it strafe.
- [ ] Easy / Hard presets change `R` (x1.6 / x0.6).
- [ ] Back button leaves Training.

## Constants I had to choose (change in the named place)
- Armor cap 100 for pickups (`ServerEngine.MAX_ARMOR`); start armor 50. HUD armor bar is out of 100.
- Level = 100 XP (`data/Prefs.kt`). XP: +10 kill, +50 win, +5 match; no XP in Training or when the host left.
- Reference accuracy when a phone has not reported one yet: 5 m (`HitConst.DEFAULT_ACCURACY_M`).
- Ability cooldown tolerance 400 ms for network jitter; revive progress is capped to real time.
- "Still" location mode = 1 s with HIGH_ACCURACY (not BALANCED, which would inflate R).
- Walking detection = accelerometer gait energy + GPS speed (step detector needs a permission).
- Zone phases: the next circle lies completely inside the previous one.
- Loot area outside BR = a circle of the lobby "zone size" around the host start position.
