package com.tacticalbr.game.core

import com.tacticalbr.game.location.destinationPoint
import com.tacticalbr.game.location.haversineMeters
import com.tacticalbr.game.model.LootItem
import com.tacticalbr.game.model.LootType
import kotlin.math.sqrt
import kotlin.random.Random

object LootGen {
    const val COUNT = 12
    private const val MIN_SPACING_M = 6.0

    /** [count] loot points inside the circle (90% of the radius), evenly split over the 4 kinds. */
    fun generate(centreLat: Double, centreLng: Double, radiusM: Double, random: Random, count: Int = COUNT): List<LootItem> {
        val kinds = LootType.values()
        val out = ArrayList<LootItem>()
        for (i in 0 until count) {
            var lat = centreLat; var lng = centreLng
            var tries = 0
            while (tries < 25) {
                val r = radiusM * 0.9 * sqrt(random.nextDouble())
                val p = destinationPoint(centreLat, centreLng, random.nextDouble() * 360.0, r)
                lat = p.lat; lng = p.lng
                val tooClose = out.any { haversineMeters(it.lat, it.lng, lat, lng) < MIN_SPACING_M }
                if (!tooClose) break
                tries++
            }
            out.add(LootItem(i + 1, kinds[i % kinds.size], lat, lng))
        }
        return out.shuffled(random).mapIndexed { idx, it -> it.copy(id = idx + 1) }
    }
}
