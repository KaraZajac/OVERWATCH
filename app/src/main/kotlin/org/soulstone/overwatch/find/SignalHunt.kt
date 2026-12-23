package org.soulstone.overwatch.find

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max

/**
 * Follows one transmitter by its signal, and decides what can be said about it.
 *
 * The estimate itself is [SourceFinder]'s. This keeps what surrounds it: how strong
 * the signal is now and at its best, whether it is still heard, whether the thing is
 * coming along with the person, how much of a turn they have made, and from all that
 * the one [State] the screen shows. No Android in here: it is tested by letting a
 * simulated person follow it.
 */
class SignalHunt(
    model: SourceFinder.Model = SourceFinder.Model(),
    private val showDeg: Float = SHOW_DEG,
    /** Whether it is heard over WiFi, as far as can be told before the first reading. */
    private var wifi: Boolean = false
) {

    enum class State {
        /** Nothing heard since the screen opened. */
        LISTENING,
        /** Heard before, and silent now for longer than it should be. */
        LOST,
        /** As strong as it was, and the person has moved well away from there. */
        WITH_YOU,
        VERY_CLOSE,
        /** There is a direction to give. */
        POINTING,
        /** Not yet, and the person has not turned all the way round here. */
        TURN,
        /** They have, and it still cannot be told. */
        UNCLEAR,
        /** Heard too seldom to say more than how strongly. */
        SLOW
    }

    enum class Trend { NONE, CLOSER, FARTHER }

    /** Somewhere the person has been, from where they are now. */
    class Spot(val bearingDeg: Float, val metres: Float, val level: Float)

    /** Everything the screen shows, at one moment. */
    class Look(
        val state: State,
        /** Signal now and at its best, dBm, smoothed. Null before the first. */
        val level: Float?, val strongest: Float?,
        val sinceHeardMs: Long?,
        /** How often it is heard. Null until known. */
        val everyMs: Long?,
        /** The wedge, when [state] is POINTING. */
        val bearingDeg: Float?, val halfWidthDeg: Float?,
        /** Where to try, when it is UNCLEAR. */
        val tryDeg: Float?,
        val trend: Trend,
        /** How much of a turn has been made here, 0 to 1. */
        val turned: Float,
        /** Signal by direction, [SECTORS] of them from north; NaN where not faced. */
        val around: FloatArray,
        /** Where it was strongest, when that is worth going back to. */
        val best: Spot?,
        val riding: Boolean,
        val wifi: Boolean,
        /** Whether the phone can tell which way it points. */
        val oriented: Boolean
    ) {
        /** Several packets overdue: [level] is what it was, not what it is. */
        val quiet: Boolean get() = (sinceHeardMs ?: 0L) > max(QUIET_MS, 3 * (everyMs ?: 0L))
    }

    private val finder = SourceFinder(model)
    val track = WalkTrack()

    private var level: Double? = null
    private var lastHeardMs: Long? = null

    private var veryClose = false

    private var bestLevel = Double.NEGATIVE_INFINITY
    private var bestX = 0.0
    private var bestY = 0.0

    // The stretch over which the signal has stayed strong and steady.
    private var strongSinceX = 0.0
    private var strongSinceY = 0.0
    private var strongLow = 0.0
    private var strongHigh = 0.0
    private var strong = false
    private var withYou = false
    // Where the person last was before they stopped, while it is with them.
    private var stillX = 0.0
    private var stillY = 0.0
    private var stillSinceMs = 0L

    private var guess: SourceFinder.Guess? = null
    private var guessAtMs = Long.MIN_VALUE
    private var pointing = false

    private val faced = LongArray(SECTORS)
    private var turnX = 0.0
    private var turnY = 0.0
    /** How far had been walked when the last turn was made. */
    private var turnedAt = 0.0
    private var lastPoseMs = Long.MIN_VALUE
    private var facing: Float? = null

    /** The way the person faces now, or null when it cannot be told. Called several
     *  times a second, after any steps have been added to [track]. */
    fun pose(facingDeg: Float?, atMs: Long) {
        val used = if (track.riding(atMs)) null else facingDeg
        facing = used
        finder.pose(atMs, track.x, track.y, used)
        val dt = if (lastPoseMs == Long.MIN_VALUE) 0L else (atMs - lastPoseMs).coerceIn(0L, 500L)
        lastPoseMs = atMs
        // A turn is made in one place. Some way off, it takes another.
        if (hypot(track.x - turnX, track.y - turnY) > NEW_TURN_M) {
            faced.fill(0L); turnX = track.x; turnY = track.y
        }
        if (used != null && lastHeardMs != null) {
            faced[sectorOf(used)] += dt
            if (turned() >= MOST_OF_A_TURN) turnedAt = track.walked
        }
        if (withYou) {
            if (hypot(track.x - stillX, track.y - stillY) > STILL_M) {
                stillX = track.x; stillY = track.y; stillSinceMs = atMs
            } else if (atMs - stillSinceMs > STILL_MS) {
                // They have stopped: parked, or put the bag down. From here it is an
                // ordinary search, begun afresh, and it takes another walk to say
                // this again.
                withYou = false; strong = false; faced.fill(0L)
                finder.keepOnlyNear(0.0)
                level?.let { bestLevel = it; bestX = track.x; bestY = track.y }
            }
        }
    }

    /** It was heard. False for a reading it already has: Android's list of networks can
     *  hold the same one twice, which its source puts down to hidden networks. */
    fun hear(rssi: Int, fromWifi: Boolean, atMs: Long): Boolean {
        val before = lastHeardMs
        if (before != null && atMs <= before) return false
        wifi = fromWifi
        finder.hear(rssi, atMs)
        // Smoothed over a second and a half; one that is seldom heard, over two readings.
        val a = if (before == null) 1.0 else max(1 - exp(-(atMs - before) / 1_500.0), 0.1).coerceAtMost(0.6)
        val now = (level ?: rssi.toDouble()).let { it + a * (rssi - it) }
        level = now
        lastHeardMs = atMs
        val near = if (wifi) VERY_CLOSE_WIFI_DB else VERY_CLOSE_DB
        veryClose = now >= if (veryClose) near - LEAVE_DB else near
        if (now > bestLevel || before == null) { bestLevel = now; bestX = track.x; bestY = track.y }
        carried(now, atMs)
        return true
    }

    /**
     * Whether it is coming along. Something that stays put is strong in one place: a
     * signal that has kept within [STEADY_DB] of itself, and above [STRONG_DB], for
     * [CARRIED_M] of ground is on the person, in their car or with somebody beside
     * them. What was learnt back there is then of no use, since it was not there.
     */
    private fun carried(now: Double, atMs: Long) {
        val floor = if (wifi) STRONG_WIFI_DB else STRONG_DB
        if (now < floor) { strong = false; withYou = false; return }
        if (!strong) {
            strong = true; strongSinceX = track.x; strongSinceY = track.y; strongLow = now; strongHigh = now
        }
        if (now < strongLow) strongLow = now
        if (now > strongHigh) strongHigh = now
        if (strongHigh - strongLow > STEADY_DB) { strong = false; return }
        if (!withYou && hypot(track.x - strongSinceX, track.y - strongSinceY) >= CARRIED_M) {
            withYou = true; stillX = track.x; stillY = track.y; stillSinceMs = atMs
        }
        if (withYou) {
            finder.keepOnlyNear(KEEP_M)
            guess = null; pointing = false
            bestLevel = now; bestX = track.x; bestY = track.y
        }
    }

    /** What is known now, for [SourceFinder.solve] on another thread, or null when
     *  there is nothing to work out. The result goes to [answer]. */
    fun evidence(atMs: Long): SourceFinder.Evidence? =
        if (lastHeardMs == null || slow() || lost(atMs)) null else finder.evidence(atMs)

    fun answer(g: SourceFinder.Guess, atMs: Long) {
        guess = g; guessAtMs = atMs
        pointing = when {
            // Once there is a direction it is kept for some way, however wide the
            // wedge gets: a few steps on, the signal is another sample of the same
            // question, and a new turn costs half a minute.
            pointing -> g.halfWidthDeg <= if (track.walked - turnedAt < LEG_M) DROP_ON_LEG_DEG else DROP_DEG
            // Part of a turn can look convincing: one side weak, the rest not heard
            // from. Told a direction then, people stop turning and walk off in it,
            // and in simulation one arrow in five pointed the wrong way.
            else -> g.halfWidthDeg <= showDeg && (turned() >= MOST_OF_A_TURN || track.riding(atMs))
        }
    }

    /** How much of a turn has been made here. Each direction wants half the time
     *  between two packets: no turn that takes under ten seconds, and none that need
     *  take over thirty. */
    private fun turned(): Float {
        val need = ((every() ?: 1_000L) / 2).coerceIn(400L, 1_200L)
        return faced.count { it >= need } / SECTORS.toFloat()
    }

    private fun every(): Long? = finder.intervalMs()

    private fun slow(): Boolean = wifi || (every() ?: 0L) > SLOW_MS

    private fun lost(atMs: Long): Boolean {
        val since = atMs - (lastHeardMs ?: return false)
        return since > if (wifi) LOST_WIFI_MS else max(LOST_MS, 8 * (every() ?: 0L))
    }

    fun look(atMs: Long): Look {
        val g = guess?.takeIf { atMs - guessAtMs < GUESS_KEPT_MS }
        val riding = track.riding(atMs)
        val turned = turned()
        val now = level
        val state = when {
            lastHeardMs == null || now == null -> State.LISTENING
            lost(atMs) -> State.LOST
            withYou -> State.WITH_YOU
            veryClose -> State.VERY_CLOSE
            slow() -> State.SLOW
            g != null && pointing -> State.POINTING
            !riding && facing != null && turned < WHOLE_TURN -> State.TURN
            else -> State.UNCLEAR
        }
        val back = hypot(bestX - track.x, bestY - track.y)
        val gone = state == State.LOST || state == State.UNCLEAR || state == State.SLOW || state == State.TURN
        return Look(
            state = state,
            level = now?.toFloat(),
            strongest = if (now == null) null else bestLevel.toFloat(),
            sinceHeardMs = lastHeardMs?.let { atMs - it },
            everyMs = every(),
            bearingDeg = if (state == State.POINTING) g?.bearingDeg else null,
            halfWidthDeg = if (state == State.POINTING) g?.halfWidthDeg else null,
            tryDeg = if (state == State.UNCLEAR) g?.likeliestDeg else null,
            trend = when {
                state != State.POINTING && state != State.UNCLEAR -> Trend.NONE
                (g?.closer ?: 0.5f) >= SURE -> Trend.CLOSER
                (g?.closer ?: 0.5f) <= 1 - SURE -> Trend.FARTHER
                else -> Trend.NONE
            },
            turned = turned,
            around = finder.around(SECTORS),
            best = if (gone && now != null && back >= BACK_M &&
                (state == State.LOST || bestLevel - now >= BACK_DB)
            ) {
                Spot(bearing(bestX - track.x, bestY - track.y), back.toFloat(), bestLevel.toFloat())
            } else null,
            riding = riding,
            wifi = wifi,
            oriented = facing != null
        )
    }

    private fun sectorOf(deg: Float): Int =
        (SourceFinder.mod360(deg.toDouble()) / 360.0 * SECTORS).toInt() % SECTORS

    private fun bearing(east: Double, north: Double): Float =
        SourceFinder.mod360(Math.toDegrees(kotlin.math.atan2(east, north))).toFloat()

    companion object {
        const val SECTORS = 24
        /** A direction is shown when its wedge is this narrow to either side, and
         *  kept until it is wider than [DROP_DEG], or for the first [LEG_M] after a
         *  turn until it is wider than [DROP_ON_LEG_DEG]. */
        const val SHOW_DEG = 60f
        private const val DROP_DEG = 72f
        /** Wider than this it is no longer a direction to walk in. */
        const val VAGUE_DEG = 75f
        private const val DROP_ON_LEG_DEG = 110f
        private const val LEG_M = 8.0
        private const val WHOLE_TURN = 0.92f
        private const val MOST_OF_A_TURN = 0.7f
        private const val NEW_TURN_M = 5.0
        private const val GUESS_KEPT_MS = 6_000L

        /** Within a few metres, for most of what the app looks for. */
        const val VERY_CLOSE_DB = -50.0
        private const val VERY_CLOSE_WIFI_DB = -40.0
        /** It has to fall this far below that to be let go of again. */
        private const val LEAVE_DB = 5.0

        private const val STRONG_DB = -72.0
        private const val STRONG_WIFI_DB = -58.0
        private const val STEADY_DB = 20.0
        private const val CARRIED_M = 70.0
        private const val KEEP_M = 10.0
        /** Moved less than this for that long is standing still. A red light can last
         *  longer; the next hundred metres say it again. */
        private const val STILL_M = 6.0
        private const val STILL_MS = 15_000L

        /** Fewer readings than one in this long give no direction in a turn anybody
         *  would make. */
        private const val SLOW_MS = 5_000L
        /** Longer than the half of a slow turn that is spent with the back to it, when
         *  something far off is not heard at all. Silence there is part of the answer. */
        private const val LOST_MS = 25_000L
        private const val LOST_WIFI_MS = 100_000L

        private const val QUIET_MS = 3_000L

        private const val SURE = 0.75f
        private const val BACK_M = 5.0
        private const val BACK_DB = 6.0
    }
}
