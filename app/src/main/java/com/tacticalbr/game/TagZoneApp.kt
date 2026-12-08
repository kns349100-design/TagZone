package com.tacticalbr.game

import android.app.Application
import com.tacticalbr.game.viewmodel.GameViewModel

class TagZoneApp : Application() {
    /** Application-scoped so the match survives Activity re-creation. */
    val game: GameViewModel by lazy { GameViewModel(this) }
}
