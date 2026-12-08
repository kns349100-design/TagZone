package com.tacticalbr.game.input

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/** Everything a player can "do" with the gun. Game logic only ever sees these events. */
sealed class InputEvent {
    object FireDown : InputEvent()
    object FireUp : InputEvent()
    object Reload : InputEvent()
    object Ability : InputEvent()
    object Ping : InputEvent()
    /** Finger drag while firing: aim nudge in degrees (-10..10). */
    data class AimTrim(val deg: Float) : InputEvent()
}

/**
 * Seam for future controllers (gloves, goggles ...). The game collects [events] and never touches
 * the touch screen, volume keys or sensors directly.
 */
interface InputProvider {
    val events: SharedFlow<InputEvent>
}

/** The only implementation for now: touch screen + volume keys + the flick sensor feed it. */
class TouchInputProvider : InputProvider {

    private val _events = MutableSharedFlow<InputEvent>(
        replay = 0, extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val events: SharedFlow<InputEvent> = _events.asSharedFlow()

    fun fireDown() { _events.tryEmit(InputEvent.FireDown) }
    fun fireUp() { _events.tryEmit(InputEvent.FireUp) }
    fun reload() { _events.tryEmit(InputEvent.Reload) }
    fun ability() { _events.tryEmit(InputEvent.Ability) }
    fun ping() { _events.tryEmit(InputEvent.Ping) }
    fun aimTrim(deg: Float) { _events.tryEmit(InputEvent.AimTrim(deg)) }
}
