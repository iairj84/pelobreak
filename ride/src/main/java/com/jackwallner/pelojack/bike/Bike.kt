package com.jackwallner.pelojack.bike

import kotlinx.coroutines.flow.StateFlow

const val MIN_RESISTANCE = 0
const val MAX_RESISTANCE = 100

data class Telemetry(
    val cadenceRpm: Int = 0,
    val powerWatts: Int = 0,
    val resistance: Int = 0,
)

enum class BikeLink { Connecting, Live, Unavailable }

interface Bike {
    /** Shown on the home screen so a simulated bike is never mistaken for the real one. */
    val label: String
    val telemetry: StateFlow<Telemetry>
    val link: StateFlow<BikeLink>
    val lastError: StateFlow<String?>

    fun start()

    /**
     * Whether the bike can move its own resistance. The original Bike cannot: its knob is the
     * only control, so screens that offer resistance buttons ask this first.
     */
    val hasResistanceMotor: Boolean

    /** Asks the resistance motor to move to [target]. Out-of-range values are clamped. */
    fun setResistance(target: Int)
}
