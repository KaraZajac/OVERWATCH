package org.soulstone.overwatch.find

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import org.soulstone.overwatch.find.SignalHunt.State
import org.soulstone.overwatch.fusion.DetectionEvent
import org.soulstone.overwatch.fusion.DetectionSource
import org.soulstone.overwatch.fusion.StatusLine

/** Where something with a known position is, from where the person is. */
class Place(
    val metres: Float,
    val bearingDeg: Float,
    /** How far off the person's own position may be, in metres. */
    val accuracyM: Float,
    /** How old the thing's position is, when it is one that moves. */
    val ageMs: Long?,
    /** How old the person's own position is. */
    val fixAgeMs: Long = 0L
) {
    /** Closer than GPS can tell: its direction is then a coin toss. */
    val here: Boolean get() = metres <= max(accuracyM, HERE_M)

    private companion object {
        const val HERE_M = 8f
    }
}

/** What the Find screen says, in one place and without Android, so it can be tested. */
object FindWords {

    private val DISTANCE = Regex("\\s@\\s\\d+\\s?m\\b")

    /** What to call it here: its row without the distance, which stands below, larger
     *  and newer. */
    fun title(e: DetectionEvent): String = e.label.replace(DISTANCE, "")

    /** For something whose position is known. [turnDeg] is how far to turn to face
     *  it, or null when the phone cannot tell which way it is pointing. */
    fun forPlace(e: DetectionEvent, p: Place?, turnDeg: Float?): StatusLine {
        if (p == null) {
            return StatusLine("Waiting for your position", listOf("The arrow needs a GPS fix."))
        }
        // Indoors or in a tunnel the last fix stands, and the person has gone on.
        val note = if (p.fixAgeMs > OLD_FIX_MS) "Your own position is ${seconds(p.fixAgeMs)} old." else note(e, p)
        if (p.here) {
            return StatusLine(
                "You're about there",
                listOfNotNull("${metres(p.metres)} away. GPS can't tell any closer.", note)
            )
        }
        val where = if (turnDeg != null) Facing.inWords(turnDeg).replaceFirstChar { it.uppercase() }
            else "To the ${Facing.compassWord(p.bearingDeg)}"
        return StatusLine(metres(p.metres), listOfNotNull(where, note))
    }

    private fun note(e: DetectionEvent, p: Place): String? = when (e.source) {
        DetectionSource.DEFLOCK -> "Where the map has it, which can be a few metres off."
        DetectionSource.WAZE -> "Where it was reported. They may have moved on."
        DetectionSource.AIRCRAFT -> {
            val s = ((p.ageMs ?: 0L) / 1000).toInt()
            when {
                e.key.startsWith("rid:") -> if (s < 5) "The drone's own position."
                    else "The drone's own position, $s s ago."
                (e.motion?.speedMps ?: 0.0) > 1.0 && s <= Motion.CARRY_S -> "Last seen $s s ago, moved on along its course."
                else -> "Last seen $s s ago."
            }
        }
        else -> null
    }

    /** For something followed by its signal. [facingDeg] is the way the person faces
     *  on the same compass as the look's bearings. */
    fun forSignal(look: SignalHunt.Look, facingDeg: Float?): StatusLine {
        val trend = when (look.trend) {
            SignalHunt.Trend.CLOSER -> "Getting closer."
            SignalHunt.Trend.FARTHER -> "Getting farther away."
            SignalHunt.Trend.NONE -> null
        }
        val back = look.best?.let { "It was strongest ${steps(it.metres)} back, ${side(it.bearingDeg, facingDeg)}." }
        return when (look.state) {
            State.LISTENING -> StatusLine(
                "Listening for it…",
                listOf(if (look.wifi) "The next WiFi scan can be half a minute away." else HOLD)
            )
            State.LOST -> StatusLine(
                "Not heard for ${seconds(look.sinceHeardMs ?: 0L)}",
                listOf(back ?: "It may be out of range, or have changed its address.")
            )
            State.WITH_YOU -> StatusLine(
                "It's moving with you",
                listOf("Check what you carry, what you wear and your car.")
            )
            State.VERY_CLOSE -> StatusLine("Very close", listOf("Within a few metres. Look around you."))
            State.POINTING -> if (look.halfWidthDeg!! <= SignalHunt.VAGUE_DEG) {
                StatusLine(
                    side(look.bearingDeg!!, facingDeg).replaceFirstChar { it.uppercase() },
                    listOfNotNull("Give or take ${tens(look.halfWidthDeg)}°.", trend)
                )
            } else when (look.trend) {
                // Some steps on from the turn that gave the direction: near something, a
                // little to one side becomes a lot.
                SignalHunt.Trend.FARTHER ->
                    StatusLine("Getting farther away", listOf("Turn around again to see where it is."))
                SignalHunt.Trend.CLOSER ->
                    StatusLine("Getting closer", listOf("A few more steps, then turn around again."))
                SignalHunt.Trend.NONE ->
                    StatusLine("Keep going a little", listOf("A few more steps, then turn around again."))
            }
            State.TURN -> StatusLine(
                "Turn around slowly",
                listOf("Once, on the spot, in about ${turnSeconds(look.everyMs)} seconds.", HOLD)
            )
            State.UNCLEAR -> when {
                look.riding -> StatusLine(
                    "No direction yet",
                    listOf("Drive around it. Going straight past, left and right look the same.")
                )
                !look.oriented -> StatusLine(
                    "Walk, and compare", listOf("The stronger the signal, the closer it is.")
                )
                else -> StatusLine(
                    "Can't tell the direction here",
                    listOfNotNull(
                        "Walk about ten steps, then turn again.",
                        trend ?: back ?: look.tryDeg?.let { "If anything, ${side(it, facingDeg)}." }
                    )
                )
            }
            State.SLOW -> StatusLine(
                "One reading ${look.everyMs?.let { "every ${seconds(it)}" } ?: "at a time"}",
                listOf(back ?: "Too few for a direction. Stop for a reading, move, and compare.")
            )
        }
    }

    /** How long to take over a turn, so that every direction gets its reading. */
    fun turnSeconds(everyMs: Long?): Int {
        val s = (everyMs ?: 1_000L) / 2_000.0 * SignalHunt.SECTORS
        return (ceil(s.coerceIn(15.0, 30.0) / 5) * 5).toInt()
    }

    private fun side(bearingDeg: Float, facingDeg: Float?): String =
        if (facingDeg == null) "to the ${Facing.compassWord(bearingDeg)}"
        else Facing.inWords(Facing.turn(facingDeg, bearingDeg))

    private fun tens(deg: Float): Int = (deg / 10f).roundToInt() * 10

    private fun steps(m: Float): String = "about ${max(5, (m / 5f).roundToInt() * 5)} m"

    fun metres(m: Float): String = when {
        m < 100f -> "${m.roundToInt()} m"
        m < 995f -> "${(m / 10f).roundToInt() * 10} m"
        else -> String.format(Locale.US, "%.1f km", m / 1000f)
    }

    fun seconds(ms: Long): String {
        val s = ms / 1000.0
        return when {
            s < 1.95 -> String.format(Locale.US, "%.1f s", s)
            s < 90 -> "${s.roundToInt()} s"
            else -> "${(s / 60).roundToInt()} min"
        }
    }

    /** For a detection the scan has dropped while the screen was open on it. */
    fun gone(placed: Boolean): String =
        if (placed) "No longer on the list. This is where it last was."
        else "No longer on the list: it has not been heard for some minutes."

    /** The line of numbers under the meter. */
    fun numbers(look: SignalHunt.Look): String {
        val now = look.level ?: return "nothing heard yet"
        return (if (look.quiet) "silent for ${seconds(look.sinceHeardMs ?: 0L)}" else "now ${dbm(now)}") +
            "  •  best ${dbm(look.strongest ?: now)}" +
            (look.everyMs?.let { "  •  every ${seconds(max(100L, it))}" } ?: "")
    }

    // A real minus sign: a hyphen reads as a dash next to the bullets.
    private fun dbm(v: Float): String = (if (v < 0) "\u2212" else "") + "${abs(v.roundToInt())} dBm"

    private const val OLD_FIX_MS = 20_000L
    private const val HOLD = "Hold the phone close to your chest, screen towards you."
}
