package org.soulstone.overwatch.find

import kotlin.math.cos
import kotlin.math.sin

/**
 * How something was moving when its position was taken, so that a position some
 * seconds old can be moved on to about where it is now.
 *
 * @param atMs when the position was true, elapsed real time
 */
data class Motion(val speedMps: Double, val trackDeg: Double, val atMs: Long) {

    /** The position [lat], [lon] as it should be by [nowMs]. A helicopter at work
     *  flies in circles, and beyond [CARRY_S] seconds straight ahead is further from
     *  the truth than where it was. */
    fun from(lat: Double, lon: Double, nowMs: Long): Pair<Double, Double> {
        val s = ((nowMs - atMs) / 1000.0).coerceIn(0.0, CARRY_S.toDouble())
        val rad = Math.toRadians(trackDeg)
        val north = speedMps * s * cos(rad); val east = speedMps * s * sin(rad)
        return (lat + north / M_PER_DEG) to
            (lon + east / (M_PER_DEG * cos(Math.toRadians(lat)).coerceAtLeast(0.01)))
    }

    companion object {
        const val CARRY_S = 20
        private const val M_PER_DEG = 111_195.0
    }
}
