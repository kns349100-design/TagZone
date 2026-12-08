package com.tacticalbr.game.hud

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HitMarkerUi(val damage: Int, val knock: Boolean, val id: Long)
data class DamageUi(val fromBearing: Float, val damage: Int, val id: Long)
data class BannerUi(val title: String, val sub: String, val id: Long)
data class FeedEntry(val text: String, val mine: Boolean, val id: Long)
data class HitResultUi(val hit: Boolean, val missMeters: Float, val radius: Float, val distance: Float, val id: Long)
data class LootUi(val progress: Float, val label: String)

/**
 * Where game events go to be shown to the player. [ScreenHud] draws on the phone screen; a future
 * goggles / glove display can implement the same interface.
 */
interface HudSink {
    fun onHitMarker(damage: Int, knock: Boolean)
    fun onDamageTaken(fromBearing: Float, damage: Int)
    fun onBanner(title: String, sub: String)
    fun onKillFeed(text: String, mine: Boolean)
    fun onHitResult(hit: Boolean, missMeters: Float, radius: Float, distance: Float)
    fun onLootProgress(progress: Float, label: String?)
    fun onScoped(active: Boolean)
    fun clear()
}

/** Phone screen implementation: exposes StateFlows that the Compose HUD collects. */
class ScreenHud(private val scope: CoroutineScope) : HudSink {

    private val _hitMarker = MutableStateFlow<HitMarkerUi?>(null)
    val hitMarker: StateFlow<HitMarkerUi?> = _hitMarker.asStateFlow()
    private val _damage = MutableStateFlow<DamageUi?>(null)
    val damage: StateFlow<DamageUi?> = _damage.asStateFlow()
    private val _banner = MutableStateFlow<BannerUi?>(null)
    val banner: StateFlow<BannerUi?> = _banner.asStateFlow()
    private val _feed = MutableStateFlow<List<FeedEntry>>(emptyList())
    val feed: StateFlow<List<FeedEntry>> = _feed.asStateFlow()
    private val _hitResult = MutableStateFlow<HitResultUi?>(null)
    val hitResult: StateFlow<HitResultUi?> = _hitResult.asStateFlow()
    private val _loot = MutableStateFlow<LootUi?>(null)
    val loot: StateFlow<LootUi?> = _loot.asStateFlow()
    private val _scoped = MutableStateFlow(false)
    val scoped: StateFlow<Boolean> = _scoped.asStateFlow()

    private var hitJob: Job? = null
    private var dmgJob: Job? = null
    private var bannerJob: Job? = null
    private var resultJob: Job? = null

    override fun onHitMarker(damage: Int, knock: Boolean) {
        _hitMarker.value = HitMarkerUi(damage, knock, SystemClock.elapsedRealtime())
        hitJob?.cancel()
        hitJob = scope.launch { delay(700L); _hitMarker.value = null }
    }

    override fun onDamageTaken(fromBearing: Float, damage: Int) {
        _damage.value = DamageUi(fromBearing, damage, SystemClock.elapsedRealtime())
        dmgJob?.cancel()
        dmgJob = scope.launch { delay(900L); _damage.value = null }
    }

    override fun onBanner(title: String, sub: String) {
        _banner.value = BannerUi(title, sub, SystemClock.elapsedRealtime())
        bannerJob?.cancel()
        bannerJob = scope.launch { delay(2000L); _banner.value = null }
    }

    override fun onKillFeed(text: String, mine: Boolean) {
        _feed.update { old -> (old + FeedEntry(text, mine, SystemClock.elapsedRealtime())).takeLast(3) }
    }

    override fun onHitResult(hit: Boolean, missMeters: Float, radius: Float, distance: Float) {
        _hitResult.value = HitResultUi(hit, missMeters, radius, distance, SystemClock.elapsedRealtime())
        resultJob?.cancel()
        resultJob = scope.launch { delay(2200L); _hitResult.value = null }
    }

    override fun onLootProgress(progress: Float, label: String?) {
        val next = if (label == null) null else LootUi(progress, label)
        if (_loot.value != next) _loot.value = next
    }

    override fun onScoped(active: Boolean) { _scoped.value = active }

    override fun clear() {
        _hitMarker.value = null; _damage.value = null; _banner.value = null
        _feed.value = emptyList(); _hitResult.value = null; _loot.value = null; _scoped.value = false
    }
}
