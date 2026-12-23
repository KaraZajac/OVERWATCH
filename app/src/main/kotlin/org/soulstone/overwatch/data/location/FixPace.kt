package org.soulstone.overwatch.data.location

/**
 * Decides whether positions are wanted every second or every fifteen.
 *
 * A mapped camera is scored by its distance at each fix, and reaches ORANGE inside
 * about 110 m. Fifteen seconds is 300 m at 45 mph. Through v0.6.3 every fix came at
 * that pace, and a drive past a camera could begin and end between two of them: in
 * simulation 24% of passes at 45 mph and 47% at 65 mph never got beyond YELLOW.
 *
 * So positions come every second while both are true:
 *  - the phone is moving at [FAST_MPS] or more, or was within the last [HOLD_MS],
 *    which covers a red light;
 *  - a mapped camera or a police report is within the range those sources look at.
 *
 * They also come every second while [following], which is the Find screen being
 * open: a person is then walking or driving by its arrow.
 *
 * Without the second half a phone would run its GPS flat out along an empty
 * motorway. Nothing is lost by it: both sources look at least 1.2 km out and a
 * camera raises nothing beyond about 400 m, so up to 115 mph the slow pace still
 * puts a fix in between.
 */
class FixPace(private val nowMs: () -> Long) {

    /** When the phone last moved fast, or null if it has not this scan. */
    private var lastFastMs: Long? = null

    /** A mapped camera or police report is within reach. */
    @Volatile
    var somethingNear: Boolean = false

    /** The Find screen is open. */
    @Volatile
    var following: Boolean = false

    /** A fix has arrived. [speedMps] is null when it does not carry a speed. */
    @Synchronized
    fun onFix(speedMps: Float?) {
        if (speedMps != null && speedMps >= FAST_MPS) lastFastMs = nowMs()
    }

    /** Whether positions are wanted every second, as things stand. */
    @Synchronized
    fun fast(): Boolean {
        if (following) return true
        val moved = lastFastMs ?: return false
        return somethingNear && nowMs() - moved < HOLD_MS
    }

    @Synchronized
    fun reset() {
        lastFastMs = null
        somethingNear = false
        following = false
    }

    companion object {
        /** About 13 mph: over a run, under traffic. */
        const val FAST_MPS = 6f
        const val HOLD_MS = 2 * 60_000L
    }
}
