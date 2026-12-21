package org.soulstone.overwatch.fusion

/** The words under the circle: a headline, and under it what it rests on, in at
 *  most two lines: on a short screen a third would run into the STOP button. */
data class StatusLine(val headline: String, val details: List<String> = emptyList())

/**
 * What the app says about a scan, in one place, so that the main screen and the
 * notification cannot disagree. No Android in here: it is tested on the JVM.
 *
 * "Nothing" is said only of what was looked at. See [ScanCoverage].
 */
object StatusWords {

    /**
     * @param events everything held, whatever the view range hides
     * @param viewRangeM "show within", in metres
     * @param noFix the scan needs a position and has none
     */
    fun forScreen(
        running: Boolean,
        events: List<DetectionEvent>,
        viewRangeM: Int,
        coverage: ScanCoverage,
        noFix: Boolean
    ): StatusLine {
        if (!running) return StatusLine("Idle — press START to begin scanning")
        val notWorking = coverage.down.takeIf { it.isNotEmpty() }
            ?.let { "Not working: ${ScanCoverage.names(it)} — tap the circle" }
        val top = events.maxByOrNull { it.score }
        if (top != null && top.level > ThreatLevel.GREEN) {
            return StatusLine("${top.label}  •  ${top.score}", listOfNotNull(notWorking))
        }

        val range = viewRangeM.toFloat()
        val within = events.count { it.visibleAt(range) }
        val nearestThing = events.filter { it.distanceMeters != null }.minByOrNull { it.distanceMeters!! }
            ?.let { "${IgnoreRules.stableLabel(it)}, ${metres(it.distanceMeters!!)}" }
        val nearest = nearestThing?.let { "Nearest: $it" }
        // The number the scale is about, with the scale. "Max score: 28" by itself
        // left it to the reader to know that 28 is nothing.
        val highest = top?.let { "Highest score: ${it.score} (alerts start at ${ThreatLevel.YELLOW.minScore})" }

        val waitingFor = ScanCoverage.names(coverage.waiting)
        return when {
            notWorking != null -> {
                val waiting = when {
                    coverage.waiting.isEmpty() -> null
                    noFix -> "Waiting for your position: $waitingFor"
                    else -> "Waiting for: $waitingFor"
                }
                StatusLine("Not everything is being checked", listOfNotNull(notWorking, waiting ?: nearest))
            }
            coverage.waiting.isNotEmpty() && noFix ->
                StatusLine("Waiting for your position", listOf("Needed for: $waitingFor"))
            coverage.waiting.isNotEmpty() ->
                StatusLine("Checking…", listOfNotNull("Waiting for: $waitingFor", nearest))
            events.isEmpty() -> StatusLine("Nothing detected")
            within == 0 ->
                StatusLine("Nothing within ${metres(range)}", listOfNotNull(nearest, highest))
            else -> StatusLine(
                "Nothing close enough to alert",
                listOfNotNull(nearestThing?.let { "Nearest of $within within ${metres(range)}: $it" }, highest)
            )
        }
    }

    /** The notification: the word after the app's name, and the line under it. */
    fun forNotification(
        events: List<DetectionEvent>,
        coverage: ScanCoverage,
        nothingYet: String
    ): Pair<String, String> {
        val top = events.maxByOrNull { it.score }
        val level = top?.level ?: ThreatLevel.GREEN
        return when {
            top != null && level > ThreatLevel.GREEN -> level.name to "${top.score}  •  ${top.label}"
            coverage.down.isNotEmpty() ->
                "LIMITED" to "Not working: ${ScanCoverage.names(coverage.down)}"
            coverage.waiting.isNotEmpty() ->
                "CHECKING" to "Waiting for: ${ScanCoverage.names(coverage.waiting)}"
            top != null -> level.name to "${top.score}  •  ${top.label}"
            else -> level.name to nothingYet
        }
    }

    private fun metres(m: Float): String =
        if (m < 1000f) "${m.toInt()} m" else String.format(java.util.Locale.US, "%.1f km", m / 1000f)
}
