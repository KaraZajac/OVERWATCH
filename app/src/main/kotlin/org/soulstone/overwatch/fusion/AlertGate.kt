package org.soulstone.overwatch.fusion

/**
 * Decides which changes in the list of detections are worth a vibration.
 *
 * Two things are:
 *  - **The overall level rises**, whatever raised it.
 *  - **A detection reaches ORANGE or RED on its own account**, also when
 *    something else has the level there already. Through v0.6.3 only the first
 *    counted, and a radio detection holds the level for five minutes after it was
 *    last heard: a stranger's smart glasses at 84 kept the level at ORANGE, and an
 *    Axon body camera at 80 came and went without a sound. COMMERCIAL is left out
 *    of this half. A street of doorbells would vibrate at every house, and it is
 *    enough that none of them can hide anything else any more.
 *
 * What keeps that from becoming noise:
 *  - One detection vibrates once per tier in [quietMs]. A score that sits on a
 *    boundary crosses it over and over (a signal a few dB either side of the
 *    strong-signal line, a camera a few metres either side of a distance band)
 *    and each crossing is the same news.
 *  - Detections from one source within [TOGETHER_MS] of its last vibration are
 *    covered by it: the four cameras of one junction, the body cameras of one
 *    patrol. Anything that goes higher is not.
 *  - A radio source that has vibrated [RUN_LIMIT] times in [RUN_MS] falls silent
 *    until that has passed, or until something goes higher. A device that changes
 *    its address with every advert is a new detection each time, and there are
 *    tools that send fake Axon adverts that way. The camera map has no such limit:
 *    nobody can add cameras to it from across the street.
 *
 * A rise of the overall level is only ever held back by the first of these.
 */
class AlertGate(
    private val quietMs: Long = 60_000L,
    private val nowMs: () -> Long
) {
    private class Buzz(val tier: ThreatLevel, val atMs: Long)

    private var lastTier = ThreatLevel.GREEN
    /** The tier each detection stood at when the list was last looked at. */
    private var standing: Map<String, ThreatLevel> = emptyMap()
    /** The last vibration each detection was part of; forgotten after [quietMs]. */
    private val told = HashMap<String, Buzz>()
    /** Each source's vibrations of the last [RUN_MS]. */
    private val bySource = HashMap<DetectionSource, ArrayDeque<Buzz>>()
    private var last: Buzz? = null

    /**
     * Tell the gate what the list holds now. Returns the tier to vibrate for, or
     * null when there is nothing new to say.
     */
    @Synchronized
    fun onEvents(events: List<DetectionEvent>): ThreatLevel? {
        val now = nowMs()
        val top = events.maxByOrNull { it.score }
        val tier = top?.level ?: ThreatLevel.GREEN
        val raisedBy = if (tier > lastTier) top else null
        lastTier = tier
        val before = standing
        standing = events.associate { idOf(it) to it.level }
        told.values.removeAll { now - it.atMs >= quietMs }

        val news = events.filter { e ->
            val reached = e.level >= ThreatLevel.ORANGE && e.source != DetectionSource.MIC &&
                e.level > (before[idOf(e)] ?: ThreatLevel.GREEN)
            val already = told[idOf(e)]
            (e === raisedBy || reached) && (already == null || e.level > already.tier)
        }
        var buzz: ThreatLevel? = null
        for ((source, found) in news.groupBy { it.source }) {
            for (e in found) told[idOf(e)] = Buzz(e.level, now)
            val level = found.maxOf { it.level }
            val raises = found.any { it === raisedBy }
            val runs = bySource.getOrPut(source) { ArrayDeque() }
            while (runs.isNotEmpty() && now - runs.first().atMs >= RUN_MS) runs.removeFirst()
            if (!raises && covered(source, level, runs, now)) continue
            runs.addLast(Buzz(level, now))
            if (buzz == null || level > buzz) buzz = level
        }
        // Asking for a vibration ends the one that is playing. A weaker one must
        // not cut a stronger one short.
        val playing = last
        if (buzz != null && playing != null && buzz < playing.tier && now - playing.atMs < PATTERN_MS) {
            return null
        }
        if (buzz != null) last = Buzz(buzz, now)
        return buzz
    }

    private fun covered(
        source: DetectionSource,
        level: ThreatLevel,
        runs: ArrayDeque<Buzz>,
        now: Long
    ): Boolean {
        val same = runs.filter { it.tier >= level }
        if (same.isEmpty()) return false
        if (now - same.last().atMs < TOGETHER_MS) return true
        return source in RADIO && same.size >= RUN_LIMIT
    }

    private fun idOf(e: DetectionEvent) = "${e.source.name}|${e.key}"

    @Synchronized
    fun reset() {
        lastTier = ThreatLevel.GREEN
        standing = emptyMap()
        told.clear()
        bySource.clear()
        last = null
    }

    companion object {
        /** One source's detections this close together share a vibration. */
        const val TOGETHER_MS = 10_000L
        const val RUN_LIMIT = 5
        const val RUN_MS = 5 * 60_000L
        /** The longest pattern the service plays, rounded up. */
        private const val PATTERN_MS = 1_500L
        /** Heard over the air, so anyone nearby can make them up. */
        private val RADIO = setOf(
            DetectionSource.BLE, DetectionSource.WIFI, DetectionSource.MIC,
            DetectionSource.HACKER, DetectionSource.TRACKER
        )
    }
}
