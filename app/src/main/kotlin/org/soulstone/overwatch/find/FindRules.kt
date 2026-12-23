package org.soulstone.overwatch.find

import org.soulstone.overwatch.fusion.ConfidenceEngine
import org.soulstone.overwatch.fusion.DetectionEvent
import org.soulstone.overwatch.fusion.DetectionSource

/**
 * Which detections the Find screen can be opened on, and what it has to go by.
 */
object FindRules {
    private val ADDRESS = Regex("(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")

    /**
     * What to listen for to follow this one by its signal: the radio address its key
     * ends in, or for a drone the key itself, since a drone is heard from more than
     * one address. Null when it is not heard at all (a mapped camera, a police report,
     * a plane), when there is no one transmitter behind it (a flood of pop-ups), and
     * for a card skimmer, which is only looked for every three minutes.
     */
    fun signalKey(e: DetectionEvent): String? = when {
        e.source == DetectionSource.DEFLOCK || e.source == DetectionSource.WAZE -> null
        e.source == DetectionSource.AIRCRAFT ->
            if (!e.key.startsWith("rid:")) null else ADDRESS.find(e.key)?.value ?: e.key
        e.key.startsWith("skim:") -> null
        else -> ADDRESS.find(e.key)?.value
    }

    fun canOpen(e: DetectionEvent): Boolean = e.hasGeo || signalKey(e) != null

    /**
     * A tracker is followed only once it has stayed with this phone for as long as
     * the app takes to call it following. A tag away from its owner is often on
     * something they lost, and a screen that leads to any of them would be a thief's
     * tool (Snatcher, CCS 2026, is a paper about exactly that).
     * One that has come along for ten minutes is the case this is for.
     */
    fun tooSoon(e: DetectionEvent): Boolean =
        e.source == DetectionSource.TRACKER && (e.stayedMs ?: 0L) < ConfidenceEngine.TRACKER_FOLLOWING_MS

    /** Whole minutes until [tooSoon] no longer holds, at least one. */
    fun minutesToGo(e: DetectionEvent): Int =
        (((ConfidenceEngine.TRACKER_FOLLOWING_MS - (e.stayedMs ?: 0L)) + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
}
