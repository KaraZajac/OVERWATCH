package org.soulstone.overwatch.find

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Where the person has got to, in metres east and north of where they started.
 *
 * On foot that is steps in the direction faced: GPS wanders by several metres,
 * which is most of the distances that matter here, and indoors there is none. A
 * vehicle takes no steps, so at [RIDING_MPS] or more it is GPS instead, and stays
 * so for [RIDING_HOLD_MS] after the last fix that fast, which covers a stop light.
 */
class WalkTrack {
    var x = 0.0; private set
    var y = 0.0; private set
    /** Metres covered, there and back alike. */
    var walked = 0.0; private set

    private var fixLat = Double.NaN
    private var fixLon = Double.NaN
    private var ridingUntilMs = Long.MIN_VALUE

    /** In a vehicle, or as good as. The way the phone is turned then says nothing
     *  about where anyone's body is. */
    fun riding(atMs: Long): Boolean = atMs < ridingUntilMs

    fun steps(count: Int, facingDeg: Float?, atMs: Long) {
        if (count == 0 || facingDeg == null || riding(atMs)) return
        val rad = Math.toRadians(facingDeg.toDouble())
        x += count * STEP_M * sin(rad)
        y += count * STEP_M * cos(rad)
        walked += count * STEP_M
    }

    /** A position fix. [speedMps] is null when it carries none. */
    fun fix(lat: Double, lon: Double, speedMps: Float?, atMs: Long) {
        val wasRiding = riding(atMs)
        if (speedMps != null && speedMps >= RIDING_MPS) ridingUntilMs = atMs + RIDING_HOLD_MS
        // Only between two fixes of one ride: the first has nothing to go from, and
        // on foot the steps have covered the ground already.
        if (wasRiding && !fixLat.isNaN()) {
            val east = (lon - fixLon) * M_PER_DEG * cos(Math.toRadians(lat))
            val north = (lat - fixLat) * M_PER_DEG
            // Two fixes a second or so apart; anything longer is a glitch.
            val moved = hypot(east, north)
            if (moved < JUMP_M) { x += east; y += north; walked += moved }
        }
        fixLat = lat; fixLon = lon
    }

    companion object {
        /** A step at an ordinary walk. People differ by 15% or so either way. */
        const val STEP_M = 0.7
        /** About 7 mph: over a jog, under a slow bicycle. */
        const val RIDING_MPS = 3.2f
        const val RIDING_HOLD_MS = 20_000L
        private const val JUMP_M = 500.0
        private const val M_PER_DEG = 111_195.0
    }
}
