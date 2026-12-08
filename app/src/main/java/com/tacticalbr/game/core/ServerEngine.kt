package com.tacticalbr.game.core

import com.tacticalbr.game.location.AimingProvider
import com.tacticalbr.game.location.ShotContext
import com.tacticalbr.game.location.SoftwareSensorAimingProvider
import com.tacticalbr.game.location.TargetContext
import com.tacticalbr.game.location.GeoPoint
import com.tacticalbr.game.location.destinationPoint
import com.tacticalbr.game.location.haversineMeters
import com.tacticalbr.game.model.AbilityType
import com.tacticalbr.game.model.ClientPacket
import com.tacticalbr.game.model.GameMode
import com.tacticalbr.game.model.LootItem
import com.tacticalbr.game.model.LootType
import com.tacticalbr.game.model.ModeConfig
import com.tacticalbr.game.model.Player
import com.tacticalbr.game.model.PlayerState
import com.tacticalbr.game.model.ServerPacket
import com.tacticalbr.game.model.Team
import com.tacticalbr.game.model.WeaponType
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** One outgoing packet. [to] == null means broadcast. */
class Out(val to: String?, val packet: ServerPacket)

class JoinOutcome(val accepted: Boolean, val reason: String?)

/**
 * The authoritative game rules. NO networking, NO Android: the Ktor host feeds it packets and
 * calls [tick] ~10x per second, then sends whatever [Out] list comes back. That keeps every rule
 * (hit circle, bullets, ammo, modes, zone, loot) unit-testable on the JVM.
 *
 * Threading: every public function takes [lock]; shared state is never touched outside it.
 */
class ServerEngine(
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: Random = Random.Default,
    private val aiming: AimingProvider = SoftwareSensorAimingProvider()
) {

    companion object {
        const val MAX_PLAYERS = 10
        const val KNOCK_TIMER_SEC = 30
        const val REVIVE_RANGE_M = 2.0
        const val REVIVE_HOLD_MS = 4000f
        const val RANGE_SLACK_M = 3.0
        const val MEDIC_RADIUS_M = 3.0
        const val MEDIC_SLACK_M = 2.0
        const val EMP_RADIUS_M = 15.0
        const val RECONNECT_GRACE_MS = 30_000L
        const val COUNTDOWN_MS = 3000L
        const val MAX_HEALTH = 100
        const val START_ARMOR = 50
        const val MAX_ARMOR = 100
        const val LOOT_RADIUS_M = 4.0
        const val LOOT_SLACK_M = 2.0
        const val LOOT_DWELL_MS = 2000L
        const val RESPAWN_MS = 5000L
        const val DUMMY_ID = "dummy"
        const val DUMMY_DISTANCE_M = 15.0
        const val DUMMY_SPEED_MPS = 0.8f
        const val ABILITY_TOLERANCE_MS = 400L
        const val MAX_SHOOTER_JUMP_M = 30.0
        const val ADS_PITCH_MIN = -13f
        const val ADS_PITCH_MAX = 18f
        const val MAX_BULLET_LIFE_MS = 2500L
        const val MAX_SPARE_MAGS = 6
        const val MOCK_MESSAGE = "Mock location detect hui - fake GPS band karo (tumhari position ignore ho rahi hai)"
    }

    private class Rt(var weapon: WeaponType, random: Random) {
        var lastFixAt = 0L
        var accuracyM = 0f
        var speed = 0f
        var bearing = 0f
        var glitchCount = 0
        var ammo = 0
        var spare = 0
        var reloadEndsAt = 0L
        var lastSeq = 0
        var lastFireAt = 0L
        val recoil = RecoilModel(random)
        var abilityReadyAt = 0L
        var shieldUntil = 0L
        var jamUntil = 0L
        var pingUntil = 0L
        var medicEndsAt = 0L
        var medicNextAt = 0L
        var lastReviveAt = 0L
        var respawnAt = 0L
        var disconnectedAt = 0L
        var lootId = -1
        var lootSince = 0L
        var dummyTurnAt = 0L
    }

    private class Bullet(
        val shooterId: String,
        val weapon: WeaponType,
        val ctx: ShotContext,
        val firedAt: Long,
        val rangeEff: Double
    ) {
        val evaluated = HashSet<String>()
        var diagMiss = -1f
        var diagRadius = 0f
        var diagDist = 0f
    }

    private val lock = Any()
    private val players = LinkedHashMap<String, Player>()
    private val rt = HashMap<String, Rt>()
    private val bullets = ArrayList<Bullet>()
    private val loot = LinkedHashMap<Int, LootItem>()

    private var config = ModeConfig()
    private var zonePlan: ZonePlan? = null
    private var matchStarted = false
    private var matchOver = false
    private var winner: Team? = null
    private var winnerId: String? = null
    private var endReason = ""
    private var hostLeft = false
    private var matchStartMs = 0L
    private var lastSecondAt = 0L
    private var lastDummyMoveAt = 0L

    @Volatile var roomCode: String = ""
    @Volatile var roomName: String = ""
    @Volatile var hostIp: String = ""

    // =========================================================================== public API

    fun playerCount(): Int = synchronized(lock) { players.values.count { !it.isDummy } }

    fun snapshot(): ServerPacket.GameStateSync = synchronized(lock) { snapshotLocked() }

    fun isMatchRunning(): Boolean = synchronized(lock) { matchStarted && !matchOver }

    /** Test / debug helper: copy of one player. */
    fun playerOf(id: String): Player? = synchronized(lock) { players[id] }

    fun lootLeft(): List<LootItem> = synchronized(lock) { loot.values.toList() }

    fun join(p: ClientPacket.JoinLobby): JoinOutcome = synchronized(lock) {
        val existing = players[p.playerId]
        var reject: String? = null
        if (hostLeft) {
            reject = "Host left"
        } else if (existing != null) {
            players[p.playerId] = existing.copy(connected = true)
            rt[p.playerId]?.disconnectedAt = 0L
        } else if (matchStarted) {
            reject = "Match already started"
        } else if (players.values.count { !it.isDummy } >= maxPlayers()) {
            reject = "Room full"
        } else {
            val team = if (fixedTeamSize() > 0) {
                if (teamCount(Team.RED) <= teamCount(Team.BLUE)) Team.RED else Team.BLUE
            } else p.team
            players[p.playerId] = Player(
                id = p.playerId, name = p.name, team = team, weapon = p.weapon,
                ability = p.ability, isHost = p.isHost, ready = p.isHost
            )
            rt[p.playerId] = Rt(p.weapon, random)
        }
        JoinOutcome(reject == null, reject)
    }

    /** The socket of [id] closed. Returns a sync to broadcast. */
    fun onDisconnected(id: String): List<Out> {
        val outs = ArrayList<Out>()
        synchronized(lock) {
            val cur = players[id] ?: return@synchronized
            if (!matchStarted) {
                players.remove(id)
                rt.remove(id)
            } else {
                players[id] = cur.copy(connected = false)
                rt[id]?.disconnectedAt = clock()
            }
            outs.add(syncOut())
        }
        return outs
    }

    /** Host app is closing: end the match with "Host left". */
    fun shutdown(): List<Out> {
        val outs = ArrayList<Out>()
        synchronized(lock) {
            hostLeft = true
            endReason = "Host left"
            if (matchStarted) matchOver = true
            outs.add(syncOut())
        }
        return outs
    }

    fun handle(from: String, p: ClientPacket): List<Out> {
        val outs = ArrayList<Out>()
        synchronized(lock) { handleLocked(from, p, outs) }
        return outs
    }

    fun tick(): List<Out> {
        val outs = ArrayList<Out>()
        synchronized(lock) { tickLocked(outs) }
        return outs
    }

    // =========================================================================== helpers

    private fun syncOut(): Out = Out(null, snapshotLocked())

    private fun snapshotLocked(): ServerPacket.GameStateSync = ServerPacket.GameStateSync(
        isMatchStarted = matchStarted,
        roomCode = roomCode,
        roomName = roomName,
        players = players.values.sortedBy { it.name },
        winnerTeam = winner,
        matchOver = matchOver,
        hostIp = hostIp,
        config = config,
        loot = loot.values.toList(),
        winnerId = winnerId,
        endReason = endReason,
        hostLeft = hostLeft
    )

    /** Fixed team size applies to Elimination / Deathmatch only (1v1, 2v2). */
    private fun fixedTeamSize(): Int =
        if (config.teamSize > 0 && (config.mode == GameMode.ELIMINATION || config.mode == GameMode.DEATHMATCH)) config.teamSize else 0

    private fun maxPlayers(): Int = fixedTeamSize().let { if (it > 0) it * 2 else MAX_PLAYERS }

    private fun teamCount(t: Team, except: String? = null): Int =
        players.values.count { !it.isDummy && it.team == t && it.id != except }

    /** Put everybody on balanced teams (host first), used when the host picks 1v1 / 2v2. */
    private fun rebalanceTeams() {
        var i = 0
        for (pl in players.values.filter { !it.isDummy }.sortedBy { if (it.isHost) 0 else 1 }) {
            val t = if (i % 2 == 0) Team.RED else Team.BLUE
            players[pl.id] = pl.copy(team = t)
            i++
        }
    }

    private fun hasPos(lat: Double, lng: Double): Boolean = lat != 0.0 || lng != 0.0

    private fun realPlayers(): List<Player> = players.values.filter { !it.isDummy }

    private fun squadKey(p: Player): String =
        if (config.mode == GameMode.BATTLE_ROYALE && config.brSolo) p.id else p.team.name

    private fun isEnemy(a: Player, b: Player): Boolean {
        if (a.id == b.id) return false
        return when (config.mode) {
            GameMode.TRAINING -> b.isDummy && !a.isDummy
            GameMode.BATTLE_ROYALE -> if (config.brSolo) !b.isDummy else a.team != b.team
            GameMode.ELIMINATION, GameMode.DEATHMATCH -> a.team != b.team
        }
    }

    private fun accOf(p: Player): Double =
        if (p.isDummy) 0.0 else accuracyOrDefault(p.accuracyM.toDouble())

    /** Dead-reckoned position of [p] at time [at]; null = unknown or older than 3 s. */
    private fun posOf(p: Player, at: Long): GeoPoint? {
        if (!p.hasFix) return null
        val r = rt[p.id] ?: return GeoPoint(p.lat, p.lng)
        val age = if (p.isDummy) 0L else max(0L, at - r.lastFixAt)
        return deadReckon(p.lat, p.lng, r.speed.toDouble(), r.bearing.toDouble(), age)
    }

    private fun ammoOut(id: String): Out? {
        val r = rt[id] ?: return null
        return Out(id, ServerPacket.AmmoSync(id, r.ammo, r.spare, r.reloadEndsAt > 0L, r.lastSeq, r.weapon))
    }

    private fun addAmmo(id: String, outs: MutableList<Out>) {
        ammoOut(id)?.let { outs.add(it) }
    }

    private fun normalize360(a: Double): Double {
        val r = ((a % 360.0) + 360.0) % 360.0
        return if (r >= 360.0) 0.0 else r
    }

    // =========================================================================== packet routing

    private fun handleLocked(from: String, p: ClientPacket, outs: MutableList<Out>) {
        when (p) {
            is ClientPacket.JoinLobby -> Unit // handled by join()
            is ClientPacket.UpdateLoadout -> if (p.playerId == from) onLoadout(p, outs)
            is ClientPacket.SetReady -> if (p.playerId == from) onReady(p, outs)
            is ClientPacket.LocationUpdate -> if (p.playerId == from) onLocation(p, outs)
            is ClientPacket.FireEvent -> if (p.shooterId == from) onFire(p, outs)
            is ClientPacket.ReloadRequest -> if (p.playerId == from) onReload(p.playerId, outs)
            is ClientPacket.ActivateAbility -> if (p.playerId == from) onAbility(p, outs)
            is ClientPacket.ReviveProgress -> if (p.reviverId == from) onRevive(p, outs)
            is ClientPacket.PingBackup -> if (p.playerId == from) onPing(p.playerId, outs)
            is ClientPacket.PlaceDummy -> if (p.playerId == from) onPlaceDummy(p.playerId, outs)
            is ClientPacket.ConfigureRoom -> if (p.hostId == from) onConfigure(p, outs)
            is ClientPacket.StartMatchRequest -> if (p.hostId == from) onStart(p, outs)
            is ClientPacket.ReturnToLobby -> if (p.hostId == from) onReturnToLobby(p, outs)
            is ClientPacket.IrHit -> if (p.victimId == from) onIrHit(p, outs)
        }
    }

    // =========================================================================== lobby

    private fun onLoadout(p: ClientPacket.UpdateLoadout, outs: MutableList<Out>) {
        val cur = players[p.playerId] ?: return
        if (matchStarted) return
        val size = fixedTeamSize()
        val team = if (size > 0 && p.team != cur.team && teamCount(p.team, p.playerId) >= size) cur.team else p.team
        players[p.playerId] = cur.copy(team = team, weapon = p.weapon, ability = p.ability)
        rt[p.playerId]?.weapon = p.weapon
        outs.add(syncOut())
    }

    private fun onReady(p: ClientPacket.SetReady, outs: MutableList<Out>) {
        val cur = players[p.playerId] ?: return
        if (matchStarted) return
        players[p.playerId] = cur.copy(ready = p.ready)
        outs.add(syncOut())
    }

    private fun onConfigure(p: ClientPacket.ConfigureRoom, outs: MutableList<Out>) {
        val host = players[p.hostId] ?: return
        if (!host.isHost || matchStarted) return
        config = p.config.copy(
            zoneRadiusM = p.config.zoneRadiusM.coerceIn(50, 300),
            scoreLimit = p.config.scoreLimit.coerceIn(5, 100),
            teamSize = p.config.teamSize.coerceIn(0, 5)
        )
        if (fixedTeamSize() > 0) rebalanceTeams()
        outs.add(syncOut())
    }

    private fun startError(host: Player): String? {
        val real = realPlayers()
        real.firstOrNull { it.isMock }?.let { return "${it.name} ka mock location ON hai - band karwao" }
        if (real.any { !it.ready }) return "Everyone must be READY"
        val bothTeams = real.any { it.team == Team.RED } && real.any { it.team == Team.BLUE }
        when (config.mode) {
            GameMode.TRAINING -> {
                if (!host.hasFix) return "Training ke liye GPS fix chahiye (khule me jao)"
            }
            GameMode.BATTLE_ROYALE -> {
                if (!host.hasFix && !hasPos(config.zoneCentreLat, config.zoneCentreLng)) {
                    return "Battle Royale ke liye host ko GPS fix chahiye"
                }
                if (config.brSolo) {
                    if (real.size < 2) return "Solo BR: kam se kam 2 players chahiye"
                } else if (!bothTeams) return "Need at least 1 player in each team"
            }
            GameMode.ELIMINATION, GameMode.DEATHMATCH -> {
                if (!bothTeams) return "Need at least 1 player in each team"
                val size = fixedTeamSize()
                if (size > 0) {
                    val red = real.count { it.team == Team.RED }
                    val blue = real.count { it.team == Team.BLUE }
                    if (red != size || blue != size) {
                        return "${size}v$size: har team me theek $size player chahiye (abhi RED $red, BLUE $blue)"
                    }
                }
            }
        }
        return null
    }

    private fun onStart(p: ClientPacket.StartMatchRequest, outs: MutableList<Out>) {
        val host = players[p.hostId]
        if (host == null || !host.isHost) { outs.add(Out(p.hostId, ServerPacket.Rejected("Only host can start"))); return }
        if (matchStarted) { outs.add(Out(p.hostId, ServerPacket.Rejected("Already started"))); return }
        val err = startError(host)
        if (err != null) { outs.add(Out(p.hostId, ServerPacket.Rejected(err))); return }
        startMatchLocked(host, outs)
    }

    private fun startMatchLocked(host: Player, outs: MutableList<Out>) {
        val now = clock()
        matchStarted = true; matchOver = false; winner = null; winnerId = null
        endReason = ""; hostLeft = false
        matchStartMs = now + COUNTDOWN_MS
        lastSecondAt = matchStartMs
        lastDummyMoveAt = matchStartMs
        bullets.clear(); loot.clear(); zonePlan = null
        players.remove(DUMMY_ID); rt.remove(DUMMY_ID)

        for (id in players.keys.toList()) {
            val pl = players[id] ?: continue
            players[id] = pl.copy(
                health = MAX_HEALTH, armor = START_ARMOR, state = PlayerState.ALIVE,
                kills = 0, deaths = 0, damageDealt = 0, placement = 0, knockedTimeRemainingSec = 0,
                reviveProgress = 0f, isShieldActive = false, isJammed = false, isPinged = false,
                respawnInSec = 0
            )
            val r = rt[id] ?: Rt(pl.weapon, random).also { rt[id] = it }
            r.weapon = pl.weapon
            r.ammo = pl.weapon.magSize; r.spare = pl.weapon.spareMag
            r.reloadEndsAt = 0L; r.lastSeq = 0; r.lastFireAt = 0L
            r.recoil.reset()
            r.abilityReadyAt = 0L; r.shieldUntil = 0L; r.jamUntil = 0L; r.pingUntil = 0L
            r.medicEndsAt = 0L; r.medicNextAt = 0L; r.lastReviveAt = 0L
            r.respawnAt = 0L; r.lootId = -1; r.lootSince = 0L
        }

        // Zone / loot centre: host's chosen centre, else the host's position right now.
        val hasCentre = hasPos(config.zoneCentreLat, config.zoneCentreLng)
        val cLat = if (hasCentre) config.zoneCentreLat else host.lat
        val cLng = if (hasCentre) config.zoneCentreLng else host.lng
        val haveCentre = hasCentre || host.hasFix
        if (haveCentre && config.mode == GameMode.BATTLE_ROYALE) {
            zonePlan = ZonePlan.generate(cLat, cLng, config.zoneRadiusM.toDouble(), random)
        }
        if (haveCentre && config.lootEnabled && config.mode != GameMode.TRAINING) {
            for (item in LootGen.generate(cLat, cLng, config.zoneRadiusM.toDouble(), random)) loot[item.id] = item
        }
        if (config.mode == GameMode.TRAINING) placeDummyLocked(host.id)

        outs.add(syncOut())
        if (loot.isNotEmpty()) outs.add(Out(null, ServerPacket.LootSpawn(loot.values.toList())))
        for (pl in realPlayers()) addAmmo(pl.id, outs)
        zonePlan?.let { outs.add(Out(null, zoneStateOf(it.stateAt(0L)))) }
    }

    private fun onReturnToLobby(p: ClientPacket.ReturnToLobby, outs: MutableList<Out>) {
        if (players[p.hostId]?.isHost != true) return
        matchStarted = false; matchOver = false; winner = null; winnerId = null; endReason = ""
        bullets.clear(); loot.clear(); zonePlan = null
        players.remove(DUMMY_ID); rt.remove(DUMMY_ID)
        for (id in players.keys.toList()) {
            val pl = players[id] ?: continue
            players[id] = pl.copy(
                ready = pl.isHost, health = MAX_HEALTH, armor = START_ARMOR, state = PlayerState.ALIVE,
                knockedTimeRemainingSec = 0, reviveProgress = 0f, isShieldActive = false,
                isJammed = false, isPinged = false, placement = 0, respawnInSec = 0
            )
        }
        for (id in players.keys.toList()) if (players[id]?.connected == false) { players.remove(id); rt.remove(id) }
        outs.add(syncOut())
    }

    // =========================================================================== position handling

    private fun onLocation(p: ClientPacket.LocationUpdate, outs: MutableList<Out>) {
        val cur = players[p.playerId] ?: return
        val r = rt[p.playerId] ?: return
        val now = clock()
        var np = cur.copy(azimuth = p.azimuth, pitch = p.pitch, accuracyM = p.accuracyM, isMock = p.isMock)
        if (p.isMock && !cur.isMock) outs.add(Out(cur.id, ServerPacket.Rejected(MOCK_MESSAGE)))
        r.accuracyM = p.accuracyM
        val acceptable = !p.isMock && hasPos(p.lat, p.lng) &&
            (p.accuracyM <= 0f || p.accuracyM <= HitConst.MAX_GOOD_ACCURACY_M)
        if (acceptable) {
            var ok = true
            if (cur.hasFix && r.lastFixAt > 0L) {
                val dt = max(0.2, (now - r.lastFixAt) / 1000.0)
                val implied = haversineMeters(cur.lat, cur.lng, p.lat, p.lng) / dt
                // impossible speed = GPS glitch; after 3 in a row accept it (real teleport / long gap)
                if (implied > HitConst.MAX_SPEED_MPS && r.glitchCount < 3) { ok = false; r.glitchCount++ }
            }
            if (ok) {
                r.glitchCount = 0
                r.lastFixAt = now
                r.speed = p.speed.coerceIn(0f, HitConst.MAX_SPEED_MPS.toFloat())
                r.bearing = p.bearing
                np = np.copy(lat = p.lat, lng = p.lng, hasFix = true)
            }
        }
        players[p.playerId] = np
    }

    // =========================================================================== firing

    private fun onFire(p: ClientPacket.FireEvent, outs: MutableList<Out>) {
        if (!matchStarted || matchOver) return
        val now = clock()
        if (now < matchStartMs) return
        val shooter0 = players[p.shooterId] ?: return
        val r = rt[p.shooterId] ?: return
        if (shooter0.state != PlayerState.ALIVE || shooter0.isMock) return
        if (shooter0.isJammed || now < r.jamUntil) return
        if (r.reloadEndsAt > 0L) return
        val weapon = r.weapon // the server's weapon, not the packet's
        if (now - r.lastFireAt < weapon.fireRateMs * 0.6) return
        if (r.ammo <= 0) { addAmmo(p.shooterId, outs); return }
        r.lastFireAt = now
        r.ammo -= 1
        r.lastSeq = p.seq
        addAmmo(p.shooterId, outs)

        // Shooter position: the fresh one from the packet if it is plausible, else the last good one.
        var shooter = shooter0.copy(azimuth = p.azimuth, pitch = p.pitch)
        val accOk = r.accuracyM <= 0f || r.accuracyM <= HitConst.MAX_GOOD_ACCURACY_M
        if (hasPos(p.lat, p.lng) && accOk) {
            val plausible = !shooter.hasFix ||
                haversineMeters(shooter.lat, shooter.lng, p.lat, p.lng) <= MAX_SHOOTER_JUMP_M
            if (plausible) { shooter = shooter.copy(lat = p.lat, lng = p.lng, hasFix = true); r.lastFixAt = now }
        }
        players[shooter.id] = shooter
        if (!shooter.hasFix) {
            outs.add(Out(shooter.id, ServerPacket.HitResult(shooter.id, false, -1f, 0f, 0f)))
            return
        }

        val ads = p.adsActive && p.pitch >= ADS_PITCH_MIN && p.pitch <= ADS_PITCH_MAX
        val moving = p.moving || r.speed > HitConst.MOVING_SPEED_MPS
        val theta = normalize360(p.azimuth + r.recoil.onShot(now, weapon).toDouble())
        val ctx = ShotContext(
            shooterId = shooter.id, weapon = weapon, lat = shooter.lat, lng = shooter.lng,
            thetaDeg = theta, ads = ads, moving = moving,
            shooterAccuracyM = accuracyOrDefault(r.accuracyM.toDouble()),
            difficultyScale = config.difficulty.rScale
        )
        val rangeEff = weapon.rangeM * (if (ads) HitConst.ADS_RANGE_FACTOR else 1.0)
        val bullet = Bullet(shooter.id, weapon, ctx, now, rangeEff)

        // Diagnostics for the MISS report: closest enemy circle to the ray at the moment of firing.
        var bestRatio = Double.MAX_VALUE
        for (e in players.values) {
            if (!isEnemy(shooter, e) || e.state != PlayerState.ALIVE) continue
            val pos = posOf(e, now) ?: continue
            val res = aiming.evaluateShot(ctx, TargetContext(e.id, pos.lat, pos.lng, accOf(e))) ?: continue
            if (!res.inFront) continue
            if (res.ratio < bestRatio) {
                bestRatio = res.ratio
                bullet.diagMiss = res.missMeters.toFloat()
                bullet.diagRadius = res.radius.toFloat()
                bullet.diagDist = res.distanceMeters.toFloat()
            }
        }
        bullets.add(bullet)
    }

    private fun updateBullets(now: Long, outs: MutableList<Out>) {
        if (bullets.isEmpty()) return
        val iter = bullets.iterator()
        while (iter.hasNext()) {
            val b = iter.next()
            if (resolveBullet(b, now, outs)) iter.remove()
        }
    }

    /** Moves the bullet front; returns true when the bullet is finished (hit or expired). */
    private fun resolveBullet(b: Bullet, now: Long, outs: MutableList<Out>): Boolean {
        val shooter = players[b.shooterId] ?: return true
        val age = now - b.firedAt
        val front = b.weapon.bulletSpeed * age / 1000.0
        var best: Player? = null
        var bestRatio = Double.MAX_VALUE
        var bestDist = Double.MAX_VALUE
        var bestMiss = 0.0
        var bestRadius = 0.0
        for (e in players.values) {
            if (!isEnemy(shooter, e) || e.state != PlayerState.ALIVE || !e.hasFix) continue
            if (b.evaluated.contains(e.id)) continue
            val pos = posOf(e, now) ?: continue
            val d = haversineMeters(b.ctx.lat, b.ctx.lng, pos.lat, pos.lng)
            if (d > front) continue // the bullet has not reached this player yet
            b.evaluated.add(e.id)
            val res = aiming.evaluateShot(b.ctx, TargetContext(e.id, pos.lat, pos.lng, accOf(e))) ?: continue
            if (!res.isHit) continue
            val ratio = res.ratio
            if (ratio < bestRatio || (ratio == bestRatio && d < bestDist)) {
                best = e; bestRatio = ratio; bestDist = d
                bestMiss = res.missMeters; bestRadius = res.radius
            }
        }
        val target = best
        if (target != null) {
            outs.add(Out(b.shooterId, ServerPacket.HitResult(
                b.shooterId, true, bestMiss.toFloat(), bestRadius.toFloat(), bestDist.toFloat()
            )))
            applyDamage(b.shooterId, target.id, b.weapon, bestDist, outs)
            return true
        }
        if (front >= b.rangeEff || age > MAX_BULLET_LIFE_MS) {
            outs.add(Out(b.shooterId, ServerPacket.HitResult(
                b.shooterId, false, b.diagMiss, b.diagRadius, b.diagDist
            )))
            return true
        }
        return false
    }

    private fun onIrHit(p: ClientPacket.IrHit, outs: MutableList<Out>) {
        if (!matchStarted || matchOver || clock() < matchStartMs) return
        val shooter = players[p.shooterId] ?: return
        val victim = players[p.victimId] ?: return
        if (!isEnemy(shooter, victim) || shooter.state != PlayerState.ALIVE) return
        val weapon = WeaponType.values().firstOrNull { it.name.equals(p.weaponId, true) } ?: shooter.weapon
        val dist = if (shooter.hasFix && victim.hasFix)
            haversineMeters(shooter.lat, shooter.lng, victim.lat, victim.lng) else 0.0
        applyDamage(shooter.id, victim.id, weapon, dist, outs)
    }

    /** Armor absorbs first, overflow hits health, Kinetic Shield halves, falloff by distance. */
    private fun applyDamage(shooterId: String, targetId: String, weapon: WeaponType, dist: Double, outs: MutableList<Out>) {
        val shooter = players[shooterId] ?: return
        val target = players[targetId] ?: return
        if (target.state != PlayerState.ALIVE) return
        val now = clock()

        var dmg = damageWithFalloff(weapon.damage, dist, weapon.rangeM)
        if (target.isShieldActive) dmg = max(1, dmg / 2)
        val absorbed = min(target.armor, dmg)
        val newArmor = target.armor - absorbed
        val newHealth = max(0, target.health - (dmg - absorbed))
        val lethal = newHealth <= 0

        val bearingToShooter =
            if (shooter.hasFix && target.hasFix)
                com.tacticalbr.game.location.bearingDegrees(target.lat, target.lng, shooter.lat, shooter.lng)
            else 0f

        outs.add(Out(shooter.id, ServerPacket.HitConfirmed(
            shooter.id, target.id, dmg, lethal, target.name, dist.toInt()
        )))
        outs.add(Out(target.id, ServerPacket.DamageTaken(target.id, shooter.name, newHealth, newArmor, dmg, bearingToShooter)))

        var t = target.copy(health = newHealth, armor = newArmor, reviveProgress = 0f)
        if (lethal) {
            if (target.isDummy) {
                t = t.copy(health = MAX_HEALTH, armor = 0)
            } else {
                rt[target.id]?.reloadEndsAt = 0L
                val directDeath = config.mode == GameMode.DEATHMATCH ||
                    (config.mode == GameMode.BATTLE_ROYALE && config.brSolo)
                t = if (directDeath) {
                    rt[target.id]?.respawnAt = if (config.mode == GameMode.DEATHMATCH) now + RESPAWN_MS else 0L
                    t.copy(state = PlayerState.DEAD, knockedTimeRemainingSec = 0, deaths = t.deaths + 1,
                        respawnInSec = if (config.mode == GameMode.DEATHMATCH) (RESPAWN_MS / 1000L).toInt() else 0)
                } else {
                    t.copy(state = PlayerState.KNOCKED, knockedTimeRemainingSec = KNOCK_TIMER_SEC)
                }
            }
        }
        players[target.id] = t
        players[shooter.id] = shooter.copy(
            damageDealt = shooter.damageDealt + dmg,
            kills = if (lethal) shooter.kills + 1 else shooter.kills
        )
        if (lethal) {
            outs.add(Out(null, ServerPacket.PlayerKnocked(target.id, target.name, shooter.name, weapon.displayName)))
            outs.add(Out(null, ServerPacket.KillFeedEvent(
                "${shooter.name} > ${target.name}  ${weapon.displayName}", now, shooter.id, shooter.team
            )))
        }
    }

    // =========================================================================== reload

    private fun onReload(id: String, outs: MutableList<Out>) {
        val p = players[id] ?: return
        val r = rt[id] ?: return
        val now = clock()
        val w = r.weapon
        val can = matchStarted && !matchOver && now >= matchStartMs && p.state == PlayerState.ALIVE &&
            r.reloadEndsAt == 0L && r.ammo < w.magSize && r.spare > 0
        if (can) r.reloadEndsAt = now + w.reloadTimeMs
        addAmmo(id, outs) // always answer with the truth so the client can drop a rejected reload ring
    }

    private fun finishReload(id: String, r: Rt, outs: MutableList<Out>) {
        val w = r.weapon
        val take = min(w.magSize - r.ammo, r.spare)
        r.ammo += take
        r.spare -= take
        r.reloadEndsAt = 0L
        addAmmo(id, outs)
    }

    // =========================================================================== abilities / ping / revive

    private fun onAbility(p: ClientPacket.ActivateAbility, outs: MutableList<Out>) {
        val c = players[p.playerId] ?: return
        val r = rt[p.playerId] ?: return
        val now = clock()
        if (!matchStarted || matchOver || now < matchStartMs) return
        if (c.state != PlayerState.ALIVE || c.ability != p.ability) return
        if (now < r.abilityReadyAt - ABILITY_TOLERANCE_MS) return // 25 s cooldown enforced here
        r.abilityReadyAt = now + p.ability.cooldownMs
        when (p.ability) {
            AbilityType.MEDIC_AURA -> { r.medicEndsAt = now + p.ability.durationMs; r.medicNextAt = now + 1000L }
            AbilityType.KINETIC_VEST -> {
                r.shieldUntil = now + p.ability.durationMs
                players[c.id] = c.copy(isShieldActive = true)
            }
            AbilityType.EMP_JAMMER -> {
                if (c.hasFix) {
                    for (id in players.keys.toList()) {
                        val e = players[id] ?: continue
                        if (!isEnemy(c, e) || e.isDummy || e.state != PlayerState.ALIVE || !e.hasFix) continue
                        if (haversineMeters(c.lat, c.lng, e.lat, e.lng) <= EMP_RADIUS_M) {
                            rt[id]?.jamUntil = now + p.ability.durationMs
                            players[id] = e.copy(isJammed = true)
                        }
                    }
                }
            }
            AbilityType.HUNTER_PULSE -> Unit // client-side audio radar
        }
        outs.add(syncOut())
    }

    private fun healTick(casterId: String) {
        val caster = players[casterId] ?: return
        if (caster.state != PlayerState.ALIVE) return
        for (id in players.keys.toList()) {
            val pl = players[id] ?: continue
            if (pl.isDummy || pl.state != PlayerState.ALIVE) continue
            val ok = pl.id == caster.id || (!isEnemy(caster, pl) && caster.hasFix && pl.hasFix &&
                haversineMeters(caster.lat, caster.lng, pl.lat, pl.lng) <= MEDIC_RADIUS_M + MEDIC_SLACK_M)
            if (ok) players[id] = pl.copy(health = min(MAX_HEALTH, pl.health + 10))
        }
    }

    private fun onPing(id: String, outs: MutableList<Out>) {
        if (config.mode == GameMode.TRAINING) { onPlaceDummy(id, outs); return }
        val me = players[id] ?: return
        if (me.state == PlayerState.DEAD) return
        players[id] = me.copy(isPinged = true)
        rt[id]?.pingUntil = clock() + 4000L
        for (mate in players.values) {
            if (mate.isDummy || mate.id == me.id || isEnemy(me, mate)) continue
            outs.add(Out(mate.id, ServerPacket.PingAlert(me.id, me.name, me.team)))
        }
    }

    private fun onRevive(p: ClientPacket.ReviveProgress, outs: MutableList<Out>) {
        val reviver = players[p.reviverId] ?: return
        val target = players[p.targetId] ?: return
        val tr = rt[p.targetId] ?: return
        if (reviver.state != PlayerState.ALIVE || target.state != PlayerState.KNOCKED) return
        if (reviver.isDummy || target.isDummy || squadKey(reviver) != squadKey(target)) return
        if (!reviver.hasFix || !target.hasFix) return
        if (haversineMeters(reviver.lat, reviver.lng, target.lat, target.lng) > REVIVE_RANGE_M + RANGE_SLACK_M) return
        val now = clock()
        // progress can never run faster than real time (guards against packet spam)
        val sinceLast = if (tr.lastReviveAt == 0L || now - tr.lastReviveAt > 1500L) 100L else now - tr.lastReviveAt
        tr.lastReviveAt = now
        val add = min(p.deltaMs.coerceIn(0L, 600L), sinceLast.coerceAtMost(600L))
        val progress = target.reviveProgress + add / REVIVE_HOLD_MS
        if (progress >= 1f) {
            players[target.id] = target.copy(
                state = PlayerState.ALIVE, health = 40, armor = 0, reviveProgress = 0f, knockedTimeRemainingSec = 0
            )
            outs.add(Out(null, ServerPacket.PlayerRevived(target.id, reviver.name)))
        } else {
            players[target.id] = target.copy(reviveProgress = progress)
        }
    }

    // =========================================================================== training dummy

    private fun onPlaceDummy(id: String, outs: MutableList<Out>) {
        if (!matchStarted || config.mode != GameMode.TRAINING) return
        if (placeDummyLocked(id)) outs.add(syncOut())
    }

    private fun placeDummyLocked(requesterId: String): Boolean {
        val me = players[requesterId] ?: return false
        if (!me.hasFix) return false
        val pt = destinationPoint(me.lat, me.lng, me.azimuth.toDouble(), DUMMY_DISTANCE_M)
        val opp = if (me.team == Team.RED) Team.BLUE else Team.RED
        players[DUMMY_ID] = Player(
            id = DUMMY_ID, name = "DUMMY", team = opp, ready = true, health = MAX_HEALTH, armor = 0,
            lat = pt.lat, lng = pt.lng, hasFix = true, isDummy = true
        )
        val r = rt[DUMMY_ID] ?: Rt(WeaponType.AK47, random).also { rt[DUMMY_ID] = it }
        val now = clock()
        r.lastFixAt = now
        r.speed = if (config.dummyWalks) DUMMY_SPEED_MPS else 0f
        r.bearing = ((me.azimuth + 90f) % 360f)
        r.dummyTurnAt = now + 6000L
        lastDummyMoveAt = now
        return true
    }

    private fun updateDummy(now: Long) {
        val d = players[DUMMY_ID] ?: return
        val r = rt[DUMMY_ID] ?: return
        val dt = max(0L, now - lastDummyMoveAt) / 1000.0
        lastDummyMoveAt = now
        r.lastFixAt = now
        if (r.speed <= 0f) return
        if (now >= r.dummyTurnAt) { r.bearing = (r.bearing + 180f) % 360f; r.dummyTurnAt = now + 6000L }
        val np = destinationPoint(d.lat, d.lng, r.bearing.toDouble(), r.speed * dt)
        players[DUMMY_ID] = d.copy(lat = np.lat, lng = np.lng)
    }

    // =========================================================================== main tick

    private fun tickLocked(outs: MutableList<Out>) {
        if (!matchStarted || matchOver) return
        val now = clock()
        if (now < matchStartMs) return
        updateDummy(now)
        updateBullets(now, outs)
        updateTimers(now, outs)
        updateLoot(now, outs)
        if (now - lastSecondAt >= 1000L) {
            lastSecondAt = now
            secondTick(now, outs)
        }
    }

    private fun updateTimers(now: Long, outs: MutableList<Out>) {
        for (id in players.keys.toList()) {
            val p = players[id] ?: continue
            if (p.isDummy) continue
            val r = rt[id] ?: continue
            if (r.reloadEndsAt > 0L && now >= r.reloadEndsAt) finishReload(id, r, outs)

            var n = p
            val shield = now < r.shieldUntil
            if (n.isShieldActive != shield) n = n.copy(isShieldActive = shield)
            val jam = now < r.jamUntil
            if (n.isJammed != jam) n = n.copy(isJammed = jam)
            if (n.isPinged && now > r.pingUntil) n = n.copy(isPinged = false)
            if (n !== p) players[id] = n

            if (r.medicNextAt > 0L && now >= r.medicNextAt) {
                healTick(id)
                r.medicNextAt += 1000L
                if (r.medicNextAt > r.medicEndsAt) r.medicNextAt = 0L
            }
            // Deathmatch respawn at full HP.
            if (config.mode == GameMode.DEATHMATCH && r.respawnAt > 0L) {
                val cur = players[id] ?: continue
                if (cur.state == PlayerState.DEAD) {
                    if (now >= r.respawnAt) {
                        r.respawnAt = 0L
                        r.ammo = r.weapon.magSize; r.spare = r.weapon.spareMag; r.reloadEndsAt = 0L
                        r.recoil.reset()
                        players[id] = cur.copy(
                            state = PlayerState.ALIVE, health = MAX_HEALTH, armor = START_ARMOR, respawnInSec = 0
                        )
                        addAmmo(id, outs)
                        outs.add(syncOut())
                    } else {
                        val left = ((r.respawnAt - now + 999L) / 1000L).toInt()
                        if (left != cur.respawnInSec) players[id] = cur.copy(respawnInSec = left)
                    }
                }
            }
        }
    }

    // =========================================================================== loot

    private fun updateLoot(now: Long, outs: MutableList<Out>) {
        if (loot.isEmpty()) return
        val radius = LOOT_RADIUS_M + LOOT_SLACK_M
        val ready = ArrayList<Pair<Player, Rt>>()
        for (p in players.values) {
            if (p.isDummy) continue
            val r = rt[p.id] ?: continue
            if (p.state != PlayerState.ALIVE || !p.hasFix || p.isMock) { r.lootId = -1; continue }
            var near: LootItem? = null
            var nearD = Double.MAX_VALUE
            for (item in loot.values) {
                val d = haversineMeters(p.lat, p.lng, item.lat, item.lng)
                if (d <= radius && d < nearD) { near = item; nearD = d }
            }
            if (near == null) { r.lootId = -1; continue }
            if (r.lootId != near.id) { r.lootId = near.id; r.lootSince = now }
            if (now - r.lootSince >= LOOT_DWELL_MS) ready.add(p to r)
        }
        if (ready.isEmpty()) return
        // First valid claim wins: earliest dwell start, then id. Exactly one winner per item.
        val sorted = ready.sortedWith(compareBy<Pair<Player, Rt>>({ it.second.lootSince }, { it.first.id }))
        var changed = false
        for ((p, r) in sorted) {
            val item = loot[r.lootId]
            if (item == null) { r.lootId = -1; continue }
            loot.remove(item.id)
            r.lootId = -1
            applyLoot(p.id, item, outs)
            changed = true
        }
        if (changed) outs.add(syncOut())
    }

    private fun applyLoot(playerId: String, item: LootItem, outs: MutableList<Out>) {
        val p = players[playerId] ?: return
        val r = rt[playerId] ?: return
        var newWeapon: WeaponType? = null
        when (item.kind) {
            LootType.MEDKIT -> players[playerId] = p.copy(health = min(MAX_HEALTH, p.health + 40))
            LootType.ARMOR -> players[playerId] = p.copy(armor = min(MAX_ARMOR, p.armor + 25))
            LootType.AMMO -> r.spare = min(r.weapon.magSize * MAX_SPARE_MAGS, r.spare + r.weapon.magSize)
            LootType.WEAPON_CRATE -> {
                val options = WeaponType.values().filter { it != r.weapon }
                val w = options[random.nextInt(options.size)]
                newWeapon = w
                r.weapon = w; r.ammo = w.magSize; r.spare = w.spareMag; r.reloadEndsAt = 0L
                r.recoil.reset()
                players[playerId] = p.copy(weapon = w)
            }
        }
        outs.add(Out(null, ServerPacket.LootClaimed(item.id, playerId, p.name, item.kind, newWeapon)))
        addAmmo(playerId, outs)
    }

    // =========================================================================== per-second logic

    private fun zoneStateOf(s: ZoneSnapshot): ServerPacket.ZoneState = ServerPacket.ZoneState(
        centreLat = s.centreLat, centreLng = s.centreLng,
        radiusM = s.radiusM.toFloat(), nextRadiusM = s.nextRadiusM.toFloat(),
        phase = s.phase, secondsToShrink = s.secondsToShrink,
        shrinking = s.shrinking, damagePerSec = s.damagePerSec
    )

    private fun secondTick(now: Long, outs: MutableList<Out>) {
        val plan = zonePlan
        val zone: ZoneSnapshot? = if (plan != null) plan.stateAt(now - matchStartMs) else null
        if (zone != null) outs.add(Out(null, zoneStateOf(zone)))

        for (id in players.keys.toList()) {
            val p0 = players[id] ?: continue
            if (p0.isDummy) continue
            val r = rt[id] ?: continue
            var p = p0

            // zone damage (ignores armor)
            if (zone != null && p.hasFix && !p.isMock && p.state != PlayerState.DEAD &&
                isOutsideZone(p.lat, p.lng, zone)
            ) {
                if (p.state == PlayerState.ALIVE) {
                    val hp = p.health - zone.damagePerSec
                    if (hp <= 0) {
                        p = p.copy(health = 0, state = PlayerState.DEAD, deaths = p.deaths + 1)
                        outs.add(Out(null, ServerPacket.KillFeedEvent("${p.name} zone me mar gaya", now)))
                        r.reloadEndsAt = 0L
                    } else p = p.copy(health = hp)
                } else {
                    p = p.copy(knockedTimeRemainingSec = p.knockedTimeRemainingSec - zone.damagePerSec)
                }
            }
            // knock bleed-out
            if (p.state == PlayerState.KNOCKED) {
                val left = p.knockedTimeRemainingSec - 1
                p = if (left <= 0) p.copy(state = PlayerState.DEAD, knockedTimeRemainingSec = 0,
                    reviveProgress = 0f, deaths = p.deaths + 1)
                else p.copy(knockedTimeRemainingSec = left)
                if (p.reviveProgress > 0f && now - r.lastReviveAt > 1500L) p = p.copy(reviveProgress = 0f)
            }
            if (p !== p0) players[id] = p
        }
        checkWinLocked(now, outs)
    }

    private fun isOut(p: Player, now: Long): Boolean {
        if (p.state != PlayerState.ALIVE) return true
        val dc = rt[p.id]?.disconnectedAt ?: 0L
        return !p.connected && dc > 0L && now - dc > RECONNECT_GRACE_MS
    }

    private fun checkWinLocked(now: Long, outs: MutableList<Out>) {
        if (matchOver) return
        val real = realPlayers()
        when (config.mode) {
            GameMode.TRAINING -> return
            GameMode.ELIMINATION -> {
                val red = real.filter { it.team == Team.RED }
                val blue = real.filter { it.team == Team.BLUE }
                val redOut = red.isNotEmpty() && red.all { isOut(it, now) }
                val blueOut = blue.isNotEmpty() && blue.all { isOut(it, now) }
                if (redOut || blueOut) {
                    val w = when { redOut && !blueOut -> Team.BLUE; blueOut && !redOut -> Team.RED; else -> null }
                    finishMatch(w, null, now, outs)
                }
            }
            GameMode.DEATHMATCH -> {
                val red = real.filter { it.team == Team.RED }.sumOf { it.kills }
                val blue = real.filter { it.team == Team.BLUE }.sumOf { it.kills }
                if (red >= config.scoreLimit || blue >= config.scoreLimit) {
                    val w = when { red > blue -> Team.RED; blue > red -> Team.BLUE; else -> null }
                    finishMatch(w, null, now, outs)
                }
            }
            GameMode.BATTLE_ROYALE -> {
                val squads = real.groupBy { squadKey(it) }
                val inSquads = squads.filter { (_, m) -> m.any { !isOut(it, now) } }.keys
                val newlyOut = squads.filter { (k, m) -> k !in inSquads && m.any { it.placement == 0 } }
                if (newlyOut.isNotEmpty()) {
                    val place = inSquads.size + 1
                    for (members in newlyOut.values) for (m in members) {
                        players[m.id]?.let { players[m.id] = it.copy(placement = place) }
                    }
                }
                if (inSquads.size <= 1 && squads.size >= 1) {
                    val key = inSquads.firstOrNull()
                    if (key == null) {
                        finishMatch(null, null, now, outs)
                    } else {
                        for (m in squads[key].orEmpty()) players[m.id]?.let { players[m.id] = it.copy(placement = 1) }
                        if (config.brSolo) finishMatch(null, key, now, outs)
                        else finishMatch(squads[key]?.firstOrNull()?.team, null, now, outs)
                    }
                }
            }
        }
    }

    private fun finishMatch(w: Team?, wId: String?, now: Long, outs: MutableList<Out>) {
        matchOver = true
        winner = w
        winnerId = wId
        val label = when {
            wId != null -> "${players[wId]?.name ?: "?"} WINS"
            w != null -> "TEAM $w WINS"
            else -> "DRAW"
        }
        outs.add(Out(null, ServerPacket.KillFeedEvent(label, now)))
        outs.add(syncOut())
    }
}
