package com.tacticalbr.game

import com.tacticalbr.game.core.Out
import com.tacticalbr.game.core.ServerEngine
import com.tacticalbr.game.location.destinationPoint
import com.tacticalbr.game.model.AbilityType
import com.tacticalbr.game.model.ClientPacket
import com.tacticalbr.game.model.GameMode
import com.tacticalbr.game.model.ModeConfig
import com.tacticalbr.game.model.PlayerState
import com.tacticalbr.game.model.ServerPacket
import com.tacticalbr.game.model.Team
import com.tacticalbr.game.model.WeaponType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Rules tests that run on the JVM with a fake clock (no Android, no sockets). */
class EngineTest {

    private var now = 1_000_000L
    private val lat = 18.5204
    private val lng = 73.8567
    private val engine = ServerEngine(clock = { now }, random = Random(5))

    private fun join(id: String, team: Team, host: Boolean = false, w: WeaponType = WeaponType.AK47,
                     a: AbilityType = AbilityType.MEDIC_AURA) {
        assertTrue(engine.join(ClientPacket.JoinLobby(id, id, team, w, a, host)).accepted)
    }

    private val lastPos = HashMap<String, DoubleArray>()

    private fun loc(id: String, la: Double, ln: Double, az: Float = 0f, acc: Float = 3f, mock: Boolean = false): List<Out> {
        if (!mock) lastPos[id] = doubleArrayOf(la, ln, az.toDouble(), acc.toDouble())
        return engine.handle(id, ClientPacket.LocationUpdate(id, la, ln, az, 0f, acc, 0f, 0f, mock))
    }

    /** Phones send a position every second; without it a victim becomes un-hittable after 3 s. */
    private fun refreshAll() {
        for ((id, p) in lastPos) engine.handle(id, ClientPacket.LocationUpdate(id, p[0], p[1], p[2].toFloat(), 0f, p[3].toFloat(), 0f, 0f, false))
    }

    private fun start(host: String, cfg: ModeConfig? = null): List<Out> {
        if (cfg != null) engine.handle(host, ClientPacket.ConfigureRoom(host, cfg))
        for (p in engine.snapshot().players) if (!p.isHost) engine.handle(p.id, ClientPacket.SetReady(p.id, true))
        val outs = engine.handle(host, ClientPacket.StartMatchRequest(host))
        now += 3100L // countdown over
        refreshAll()
        return outs
    }

    private fun fire(id: String, az: Float, seq: Int, la: Double, ln: Double, w: WeaponType = WeaponType.AK47) =
        engine.handle(id, ClientPacket.FireEvent(id, w, la, ln, az, 0f, now, false, false, seq))

    private inline fun <reified T : ServerPacket> List<Out>.all(): List<T> = map { it.packet }.filterIsInstance<T>()

    /** Tick every 100 ms for [ms] and collect everything sent. */
    private fun run(ms: Long): List<Out> {
        val all = ArrayList<Out>()
        var t = 0L
        while (t < ms) {
            now += 100L; t += 100L
            if (t % 1000L == 0L) refreshAll()
            all.addAll(engine.tick())
        }
        return all
    }

    private fun duel(): Pair<Double, Double> {
        join("A", Team.RED, host = true); join("B", Team.BLUE)
        loc("A", lat, lng)
        val v = destinationPoint(lat, lng, 0.0, 20.0)
        loc("B", v.lat, v.lng)
        val outs = start("A")
        assertTrue(engine.snapshot().isMatchStarted)
        assertTrue(outs.isNotEmpty())
        return v.lat to v.lng
    }

    @Test fun bulletTravelsBeforeItHits() {
        duel()
        fire("A", 0f, 1, lat, lng)
        val early = run(100)                              // 20 m / 80 m/s = 0.25 s
        assertTrue(early.all<ServerPacket.HitResult>().isEmpty())
        val later = run(300)
        val hr = later.all<ServerPacket.HitResult>()
        assertEquals(1, hr.size)
        assertTrue(hr[0].hit)
        assertEquals(20.0, hr[0].distance.toDouble(), 0.1)
        val b = engine.playerOf("B")!!
        assertEquals(100, b.health); assertEquals(25, b.armor)    // 25 dmg eaten by 50 armor
    }

    @Test fun shotThatMissesReportsMissDistance() {
        duel()
        fire("A", 40f, 1, lat, lng)                       // 40 deg off
        val hr = run(1200).all<ServerPacket.HitResult>()
        assertEquals(1, hr.size)
        assertFalse(hr[0].hit)
        assertTrue(hr[0].missMeters > 10f)
        assertTrue(hr[0].radius >= 2f)
    }

    @Test fun teammatesAreNeverHit() {
        join("A", Team.RED, host = true); join("C", Team.RED); join("B", Team.BLUE)
        loc("A", lat, lng)
        val v = destinationPoint(lat, lng, 0.0, 15.0)
        loc("C", v.lat, v.lng)
        val far = destinationPoint(lat, lng, 180.0, 15.0)
        loc("B", far.lat, far.lng)
        start("A")
        fire("A", 0f, 1, lat, lng)
        val hr = run(1200).all<ServerPacket.HitResult>()
        assertFalse(hr[0].hit)
        assertEquals(50, engine.playerOf("C")!!.armor)
    }

    @Test fun serverTracksAmmoAndReload() {
        duel()
        var seq = 0
        var lastAmmo = -1
        for (i in 0 until 40) {
            now += 130L; seq++
            val a = fire("A", 0f, seq, lat, lng).all<ServerPacket.AmmoSync>()
            if (a.isNotEmpty()) lastAmmo = a.last().ammo
        }
        assertEquals(0, lastAmmo)                               // 30 shots max, extra ones ignored
        val rel = engine.handle("A", ClientPacket.ReloadRequest("A")).all<ServerPacket.AmmoSync>()
        assertTrue(rel.last().reloading)
        assertTrue(fire("A", 0f, 99, lat, lng).all<ServerPacket.AmmoSync>().isEmpty()) // cannot fire while reloading
        val done = run(2100).all<ServerPacket.AmmoSync>()
        assertEquals(30, done.last().ammo); assertEquals(60, done.last().spare)
        assertFalse(done.last().reloading)
    }

    @Test fun fireRateGuardDropsSpam() {
        duel()
        fire("A", 0f, 1, lat, lng)
        now += 10L
        assertTrue(fire("A", 0f, 2, lat, lng).isEmpty())
    }

    @Test fun abilityCooldownIsEnforcedOnTheServer() {
        join("A", Team.RED, host = true, a = AbilityType.KINETIC_VEST); join("B", Team.BLUE)
        loc("A", lat, lng); loc("B", lat + 0.001, lng)
        start("A")
        engine.handle("A", ClientPacket.ActivateAbility("A", AbilityType.KINETIC_VEST))
        run(100)
        assertTrue(engine.playerOf("A")!!.isShieldActive)
        run(6200)
        assertFalse(engine.playerOf("A")!!.isShieldActive)
        engine.handle("A", ClientPacket.ActivateAbility("A", AbilityType.KINETIC_VEST))   // ~6 s after: refused
        run(100)
        assertFalse(engine.playerOf("A")!!.isShieldActive)
        run(19000)
        engine.handle("A", ClientPacket.ActivateAbility("A", AbilityType.KINETIC_VEST))   // > 25 s: ok
        run(100)
        assertTrue(engine.playerOf("A")!!.isShieldActive)
    }

    @Test fun mockLocationIsFlaggedAndBlocksStart() {
        join("A", Team.RED, host = true); join("B", Team.BLUE)
        val outs = loc("B", lat, lng, mock = true)
        assertTrue(outs.all<ServerPacket.Rejected>().isNotEmpty())
        assertTrue(engine.playerOf("B")!!.isMock)
        assertFalse(engine.playerOf("B")!!.hasFix)
        engine.handle("B", ClientPacket.SetReady("B", true))
        val start = engine.handle("A", ClientPacket.StartMatchRequest("A")).all<ServerPacket.Rejected>()
        assertEquals(1, start.size)
        assertFalse(engine.snapshot().isMatchStarted)
    }

    @Test fun gpsGlitchJumpsAreIgnored() {
        join("A", Team.RED, host = true)
        loc("A", lat, lng)
        now += 1000L
        val far = destinationPoint(lat, lng, 0.0, 500.0)                // 500 m in 1 s
        loc("A", far.lat, far.lng)
        assertEquals(lat, engine.playerOf("A")!!.lat, 1e-9)
        loc("A", far.lat, far.lng); loc("A", far.lat, far.lng); loc("A", far.lat, far.lng)
        assertEquals(far.lat, engine.playerOf("A")!!.lat, 1e-9)           // 4th time: real teleport accepted
    }

    @Test fun trainingDummyStandsAhead15mAndTakesHits() {
        join("A", Team.RED, host = true)
        loc("A", lat, lng, az = 0f)
        start("A", ModeConfig(mode = GameMode.TRAINING))
        val d = engine.playerOf(ServerEngine.DUMMY_ID)
        assertNotNull(d)
        assertEquals(15.0, com.tacticalbr.game.location.haversineMeters(lat, lng, d!!.lat, d.lng), 0.05)
        fire("A", 0f, 1, lat, lng)
        val hr = run(800).all<ServerPacket.HitResult>()
        assertEquals(1, hr.size); assertTrue(hr[0].hit)
        assertTrue(engine.snapshot().matchOver.not())
    }

    @Test fun deathmatchRespawnsAfterFiveSeconds() {
        join("A", Team.RED, host = true, w = WeaponType.AWM); join("B", Team.BLUE)
        loc("A", lat, lng); val v = destinationPoint(lat, lng, 0.0, 10.0); loc("B", v.lat, v.lng)
        start("A", ModeConfig(mode = GameMode.DEATHMATCH))
        for (i in 1..2) { fire("A", 0f, i, lat, lng, WeaponType.AWM); run(1600) }   // 90 -> armor 50 + 40 hp
        val b = engine.playerOf("B")!!
        assertEquals(PlayerState.DEAD, b.state)                         // no knock in deathmatch
        run(5200)
        assertEquals(PlayerState.ALIVE, engine.playerOf("B")!!.state)
        assertEquals(100, engine.playerOf("B")!!.health)
        assertEquals(1, engine.playerOf("A")!!.kills)
    }

    @Test fun battleRoyaleZoneDamagesOutsidePlayersByPhase() {
        join("A", Team.RED, host = true); join("B", Team.BLUE)
        loc("A", lat, lng)
        val out = destinationPoint(lat, lng, 0.0, 200.0)
        loc("B", out.lat, out.lng)
        val outs = start("A", ModeConfig(mode = GameMode.BATTLE_ROYALE, zoneRadiusM = 120))
        assertTrue(outs.all<ServerPacket.ZoneState>().isNotEmpty())
        run(5000)
        val hpB = engine.playerOf("B")!!.health
        assertTrue("hp=$hpB", hpB in 85..92)                             // 2 hp/s in phase 1
        assertEquals(100, engine.playerOf("A")!!.health)
    }

    @Test fun lootClaimRaceHasExactlyOneWinner() {
        join("A", Team.RED, host = true); join("B", Team.BLUE)
        loc("A", lat, lng)
        loc("B", lat, lng)
        start("A", ModeConfig(mode = GameMode.ELIMINATION, lootEnabled = true, zoneRadiusM = 100))
        val items = engine.lootLeft()
        assertEquals(12, items.size)
        val target = items[0]
        // both players end up on the same loot point (a jump > 12 m/s is first treated as a GPS glitch,
        // the 4th identical fix is accepted as a real move)
        for (step in 0 until 4) { now += 1000L; loc("A", target.lat, target.lng); loc("B", target.lat, target.lng) }
        val claims = ArrayList<ServerPacket.LootClaimed>()
        claims.addAll(run(2600).all<ServerPacket.LootClaimed>())
        val forTarget = claims.filter { it.lootId == target.id }
        assertEquals(1, forTarget.size)
        assertEquals("A", forTarget[0].playerId)                         // same dwell start -> lower id wins
        assertEquals(11, engine.lootLeft().size)
        assertFalse(engine.lootLeft().any { it.id == target.id })
    }
}

/** 1v1 / 2v2 formats. */
class FormatTest {
    private var now = 1_000_000L
    private val engine = ServerEngine(clock = { now }, random = Random(9))

    private fun join(id: String, host: Boolean = false) =
        engine.join(ClientPacket.JoinLobby(id, id, Team.RED, WeaponType.AK47, AbilityType.MEDIC_AURA, host))

    private fun fmt(size: Int) =
        engine.handle("A", ClientPacket.ConfigureRoom("A", ModeConfig(mode = GameMode.ELIMINATION, teamSize = size)))

    @Test fun duelAutoBalancesAndRejectsThirdPlayer() {
        assertTrue(join("A", true).accepted)
        fmt(1)
        assertTrue(join("B").accepted)
        val teams = engine.snapshot().players.associate { it.id to it.team }
        assertEquals(Team.RED, teams["A"]); assertEquals(Team.BLUE, teams["B"])   // joiner lands on the other team
        val third = join("C")
        assertFalse(third.accepted); assertEquals("Room full", third.reason)
    }

    @Test fun squad2v2NeedsExactlyTwoPerTeam() {
        join("A", true); join("B"); join("C")
        fmt(2)
        engine.handle("B", ClientPacket.SetReady("B", true)); engine.handle("C", ClientPacket.SetReady("C", true))
        val bad = engine.handle("A", ClientPacket.StartMatchRequest("A")).map { it.packet }.filterIsInstance<ServerPacket.Rejected>()
        assertEquals(1, bad.size)                                         // 3 players: not 2v2
        assertTrue(join("D").accepted)
        engine.handle("D", ClientPacket.SetReady("D", true))
        val s = engine.snapshot().players
        assertEquals(2, s.count { it.team == Team.RED }); assertEquals(2, s.count { it.team == Team.BLUE })
        engine.handle("A", ClientPacket.StartMatchRequest("A"))
        assertTrue(engine.snapshot().isMatchStarted)
    }

    @Test fun cannotSwitchIntoAFullTeam() {
        join("A", true); fmt(1); join("B")
        engine.handle("B", ClientPacket.UpdateLoadout("B", Team.RED, WeaponType.AK47, AbilityType.MEDIC_AURA))
        assertEquals(Team.BLUE, engine.playerOf("B")!!.team)
    }

    @Test fun customFormatAllowsAnySizes() {
        join("A", true); join("B"); join("C")
        fmt(0)
        engine.handle("B", ClientPacket.UpdateLoadout("B", Team.BLUE, WeaponType.AK47, AbilityType.MEDIC_AURA))
        engine.handle("B", ClientPacket.SetReady("B", true)); engine.handle("C", ClientPacket.SetReady("C", true))
        engine.handle("A", ClientPacket.StartMatchRequest("A"))
        assertTrue(engine.snapshot().isMatchStarted)                      // 2 RED vs 1 BLUE is fine in custom
    }
}
