package org.soulstone.overwatch.fusion

import org.soulstone.overwatch.fusion.SourceHealth.Status

/**
 * Which of the sources a scan was asked to run can look at all right now.
 *
 * An empty list of detections means something only when the sources behind it are
 * working. Through v0.6.3 the main screen said "All clear" over a green circle
 * whenever the list was empty: in the seconds before any source had answered,
 * with no network, and on a phone without Google Play services, where a position
 * never comes. All three were seen 24 m from a mapped camera. So green now means
 * that every source that is switched on has looked.
 *
 * Counted are the five sources with a scan of their own. COMMERCIAL, HACKER and
 * TRACKER ride the two radio scans and would only repeat what those say.
 */
data class ScanCoverage(
    /** Switched on and unable to look; its row says why. */
    val down: List<DetectionSource> = emptyList(),
    /** Switched on and yet to look for the first time. */
    val waiting: List<DetectionSource> = emptyList()
) {
    /** True when "nothing found" can be taken at its word. */
    val complete: Boolean get() = down.isEmpty() && waiting.isEmpty()

    companion object {
        /** The sources with a scan of their own, in the order the sheet has them. */
        val MAIN = listOf(
            DetectionSource.BLE, DetectionSource.WIFI, DetectionSource.DEFLOCK,
            DetectionSource.WAZE, DetectionSource.AIRCRAFT
        )

        /**
         * @param states the status of every source this scan was asked to run.
         *
         * One that was never set up does not count against the rest: WAZE ships
         * switched on and without a key, and a warning that every new install
         * shows from the first minute is one nobody reads. If nothing else is
         * switched on, though, then nothing is being looked for, and that has to
         * be said.
         */
        fun of(states: Map<DetectionSource, Status>): ScanCoverage {
            fun having(vararg wanted: Status) = MAIN.filter { states[it] in wanted }
            val down = having(Status.FAILED)
            val waiting = having(Status.UNKNOWN, Status.WAITING)
            val notSetUp = having(Status.NOT_SET_UP)
            val alone = notSetUp.isNotEmpty() && down.isEmpty() && waiting.isEmpty() &&
                having(Status.OK).isEmpty()
            return ScanCoverage(down = if (alone) notSetUp else down, waiting = waiting)
        }

        /** "camera map", "camera map and aircraft", "WiFi, camera map and aircraft". */
        fun names(sources: List<DetectionSource>): String {
            val words = sources.map { plainName(it) }
            return if (words.size < 2) words.joinToString()
            else words.dropLast(1).joinToString() + " and " + words.last()
        }

        /** What a source looks at, for a sentence. The sheet's row names are the
         *  scanners' own. */
        private fun plainName(source: DetectionSource): String = when (source) {
            DetectionSource.BLE -> "Bluetooth"
            DetectionSource.WIFI -> "WiFi"
            DetectionSource.DEFLOCK -> "camera map"
            DetectionSource.WAZE -> "police reports"
            DetectionSource.AIRCRAFT -> "aircraft"
            DetectionSource.MIC -> "commercial gear"
            DetectionSource.HACKER -> "hacker gear"
            DetectionSource.TRACKER -> "trackers"
        }
    }
}
