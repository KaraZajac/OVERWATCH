package org.soulstone.overwatch.find

import android.os.SystemClock
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.soulstone.overwatch.fusion.DetectionEvent
import org.soulstone.overwatch.fusion.DetectionSource

/**
 * What the Find screen is open on, for the parts of the app that then work
 * differently: the scanners hand over every reading of that one device, positions
 * are asked for each second, and a followed aircraft is looked up more often.
 *
 * The readings come from here and not from the store, which holds a detection's
 * latest state and leaves out an advert that scores under its threshold.
 */
object Finding {
    /** One time it was heard. [atMs] is elapsed real time. */
    data class Reading(val rssi: Int, val wifi: Boolean, val atMs: Long)

    private val _target = MutableStateFlow<DetectionEvent?>(null)
    val target: StateFlow<DetectionEvent?> = _target.asStateFlow()

    @Volatile private var listeningFor: String? = null

    /** Whether it was last heard over WiFi, which Android gives far fewer readings of. */
    @Volatile var overWifi: Boolean = false
        private set

    private val _readings = MutableSharedFlow<Reading>(
        extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val readings: SharedFlow<Reading> = _readings.asSharedFlow()

    /** Open on [event], or go on with it as it has since become. */
    fun follow(event: DetectionEvent) {
        if (event.key != _target.value?.key) overWifi = event.source == DetectionSource.WIFI
        listeningFor = if (FindRules.tooSoon(event)) null else FindRules.signalKey(event)
        _target.value = event
    }

    fun stop() {
        listeningFor = null
        overWifi = false
        _target.value = null
    }

    /** For a scanner's loop: wait [normalMs], but only [followMs] while the screen is
     *  open on something [isMine] picks out, or from when it is opened on one. */
    suspend fun pause(normalMs: Long, followMs: Long, isMine: (DetectionEvent) -> Boolean) {
        withTimeoutOrNull(normalMs) {
            delay(followMs)
            target.first { it != null && isMine(it) }
        }
    }

    /** The scanners call this for everything they hear, so it has to cost nothing
     *  while no one is looking. [atMs] is when it was heard, elapsed real time, or
     *  null for just now. True when it was the one being followed. */
    fun heard(key: String, rssi: Int, wifi: Boolean, atMs: Long? = null): Boolean {
        val want = listeningFor ?: return false
        // 127 is Bluetooth's "not measured".
        if (rssi >= 0 || !want.equals(key, ignoreCase = true)) return false
        overWifi = wifi
        _readings.tryEmit(Reading(rssi, wifi, atMs ?: SystemClock.elapsedRealtime()))
        return true
    }
}
