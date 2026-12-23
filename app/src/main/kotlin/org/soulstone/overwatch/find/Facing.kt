package org.soulstone.overwatch.find

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Which way the person holding the phone faces, from its rotation-vector sensor.
 *
 * Android's own getOrientation() gives the direction of the phone's top edge. That
 * is right for a phone lying flat and means nothing for one held upright, whose top
 * edge points at the sky. People hold it anywhere in between, so this takes the top
 * edge and the back of the phone together: flat, the top edge points away from
 * whoever is looking at it; upright, the back does; halfway, both do.
 */
object Facing {

    /**
     * @param v the sensor's values: the rotation's x, y and z, and its w where the
     *   phone sends it
     * @param quarterTurns how the screen's content is turned, 0 to 3, as in
     *   Surface.ROTATION_0 to ROTATION_270
     * @return degrees clockwise from the sensor's north, or null when the phone is
     *   held so that it cannot be told
     */
    fun of(v: FloatArray, quarterTurns: Int): Float? {
        if (v.size < 3) return null
        val x = v[0].toDouble(); val y = v[1].toDouble(); val z = v[2].toDouble()
        val w = if (v.size > 3) v[3].toDouble() else sqrt((1 - x * x - y * y - z * z).coerceAtLeast(0.0))
        // The phone's axes in the world, east and north parts only: right edge, top
        // edge, and out of the screen.
        val rightE = 1 - 2 * (y * y + z * z); val rightN = 2 * (x * y + z * w)
        val topE = 2 * (x * y - z * w); val topN = 1 - 2 * (x * x + z * z)
        val outE = 2 * (x * z + y * w); val outN = 2 * (y * z - x * w)
        // Which edge is up, for a screen that has turned with the phone.
        val (upE, upN) = when (quarterTurns and 3) {
            0 -> topE to topN
            1 -> rightE to rightN
            2 -> -topE to -topN
            else -> -rightE to -rightN
        }
        val e = upE - outE; val n = upN - outN
        // Put this way round so that a NaN, which some sensors send now and then, ends
        // here as well: let through, it would spoil the walk for good.
        if (!(hypot(e, n) >= 0.25)) return null
        return mod360(Math.toDegrees(atan2(e, n)))
    }

    private fun mod360(deg: Double): Float = SourceFinder.mod360(deg).toFloat()

    /** The turn from one direction to another, -180 to 180, right positive. */
    fun turn(fromDeg: Float, toDeg: Float): Float {
        val d = SourceFinder.mod360((toDeg - fromDeg).toDouble()).toFloat()
        return if (d > 180f) d - 360f else d
    }

    /** A direction relative to the way faced, in words. */
    fun inWords(turnDeg: Float): String {
        val side = if (turnDeg < 0) "left" else "right"
        val a = abs(turnDeg)
        return when {
            a <= 20f -> "straight ahead"
            a <= 65f -> "ahead, to your $side"
            a <= 115f -> "to your $side"
            a <= 160f -> "behind you, to your $side"
            else -> "behind you"
        }
    }

    /** A direction by the compass, in words. */
    fun compassWord(bearingDeg: Float): String =
        POINTS[((SourceFinder.mod360(bearingDeg.toDouble()) + 22.5) / 45.0).toInt() % 8]

    private val POINTS = listOf(
        "north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"
    )
}
