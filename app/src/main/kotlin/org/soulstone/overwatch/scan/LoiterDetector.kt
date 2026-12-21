package org.soulstone.overwatch.scan

import android.location.Location

/**
 * Tells an aircraft that is circling from one that is going somewhere, by the
 * positions the ADS-B feed gave for it at each poll, one a minute.
 *
 * It looks at every stretch of the last [MAX_SPAN_MS] that ends now and is at least
 * [MIN_SPAN_MS] long. The aircraft circles if in one of them it stayed within
 * [RADIUS_M] of the middle of where it was, and flew at least [LAPS] times as far
 * as it ever got from there. For a full circle that number is 6.3, for a there and
 * back 4, for a straight line 2. One that stayed within [HOVER_M] counts too: that
 * is a helicopter holding still.
 *
 * Through v0.6.3 all of the last 15 minutes had to lie within the 5 km, and that
 * was the whole test. Both halves were wrong. A helicopter that flew in from 30
 * nautical miles out brought its approach with it, so it was called circling only
 * once that had aged out, about 14 minutes after it had begun. And an aircraft
 * flying dead straight at 80 knots or less stays within 5 km of its own middle for
 * the first four minutes, so about one such fly-past in five was called circling
 * for a poll or two.
 *
 * In simulation this one takes about 5 minutes for orbits of 0.8 to 2 km, 6 to 8
 * for racetracks, and 12 for a wide slow orbit (3 km at 50 knots, where one lap
 * takes that long). It called no straight flight circling, and none of the light
 * aircraft landing at an airfield, which a simpler rule (less than 60% of the
 * distance flown between start and end) did for one in five.
 */
class LoiterDetector {

    private class Sample(val lat: Double, val lon: Double, val speedMps: Double?, val atMs: Long)

    private val tracks = HashMap<String, ArrayDeque<Sample>>()

    /** Add one poll's contacts. [nowMs] is on a clock that only runs forwards. */
    fun record(contacts: List<AircraftClient.Contact>, nowMs: Long) {
        for (c in contacts) {
            tracks.getOrPut(c.icaoHex) { ArrayDeque() }
                .addLast(Sample(c.lat, c.lon, c.groundSpeedKt?.let { it * MPS_PER_KNOT }, nowMs))
        }
        val cutoff = nowMs - MAX_SPAN_MS
        tracks.values.removeAll { track ->
            while (track.isNotEmpty() && track.first().atMs < cutoff) track.removeFirst()
            track.isEmpty()
        }
    }

    fun isCircling(icaoHex: String): Boolean {
        val track = tracks[icaoHex] ?: return false
        val now = track.last().atMs
        return (0..track.size - MIN_SAMPLES).any { from ->
            now - track[from].atMs >= MIN_SPAN_MS && goesRound(track.subList(from, track.size))
        }
    }

    private fun goesRound(part: List<Sample>): Boolean {
        val midLat = part.sumOf { it.lat } / part.size
        val midLon = part.sumOf { it.lon } / part.size
        val reach = part.maxOf { metres(midLat, midLon, it.lat, it.lon) }
        if (reach > RADIUS_M) return false
        if (reach <= HOVER_M) return true

        // The distance flown comes from its speed where the feed gives one: a
        // helicopter can fly a whole circle between two polls and look as if it
        // had not moved.
        var flown = 0.0
        for (i in 1 until part.size) {
            val a = part[i - 1]
            val b = part[i]
            val direct = metres(a.lat, a.lon, b.lat, b.lon)
            val bySpeed = if (a.speedMps == null || b.speedMps == null) 0.0
                else (a.speedMps + b.speedMps) / 2 * (b.atMs - a.atMs) / 1000.0
            flown += maxOf(direct, bySpeed)
        }
        return flown >= reach * LAPS
    }

    fun clear() = tracks.clear()

    private fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val out = FloatArray(1)
        Location.distanceBetween(lat1, lon1, lat2, lon2, out)
        return out[0].toDouble()
    }

    companion object {
        const val MAX_SPAN_MS = 15L * 60L * 1000L
        const val MIN_SPAN_MS = 4L * 60L * 1000L
        const val MIN_SAMPLES = 3
        const val RADIUS_M = 5_000.0
        /** Distance flown over the furthest it got from the middle. */
        const val LAPS = 5.0
        const val HOVER_M = 700.0
        private const val MPS_PER_KNOT = 0.514444
    }
}
