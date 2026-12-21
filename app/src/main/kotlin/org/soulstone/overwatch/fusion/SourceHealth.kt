package org.soulstone.overwatch.fusion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What each source can do right now, so the UI can tell "looked, and found
 * nothing" from "could not look".
 *
 * Every source reports, and only [Status.OK] stands behind an empty list.
 * [ScanCoverage] puts the sources together for the screen, the bubble and the
 * notification.
 */
object SourceHealth {

    enum class Status {
        /** Nothing heard from it yet. Also every source of a scan that is not running. */
        UNKNOWN,
        /** Looking. */
        OK,
        /** Up, and waiting for something it cannot do without: a first position. */
        WAITING,
        /** Not looking; the message says why. */
        FAILED,
        /** Not looking because the user has not set it up. That is a choice and
         *  not a fault: WAZE ships switched on, and needs a key or a decision. */
        NOT_SET_UP
    }

    data class Health(
        val status: Status = Status.UNKNOWN,
        val lastFetchMs: Long = 0L,
        /** Shown on the source's row: the reason when it is not looking, a note
         *  under one that is. */
        val message: String? = null
    )

    private val flows: Map<DetectionSource, MutableStateFlow<Health>> =
        DetectionSource.values().associateWith { MutableStateFlow(Health()) }

    // One read-only view per source, so the UI gets the same instance on every
    // recomposition (a fresh wrapper would restart collectAsState each time).
    private val views: Map<DetectionSource, StateFlow<Health>> =
        flows.mapValues { it.value.asStateFlow() }

    val ble: StateFlow<Health> = flowFor(DetectionSource.BLE)
    val wifi: StateFlow<Health> = flowFor(DetectionSource.WIFI)
    val deflock: StateFlow<Health> = flowFor(DetectionSource.DEFLOCK)
    val waze: StateFlow<Health> = flowFor(DetectionSource.WAZE)
    val aircraft: StateFlow<Health> = flowFor(DetectionSource.AIRCRAFT)
    val mic: StateFlow<Health> = flowFor(DetectionSource.MIC)

    fun flowFor(source: DetectionSource): StateFlow<Health> = views.getValue(source)

    fun record(source: DetectionSource, ok: Boolean, message: String? = null) =
        record(source, if (ok) Status.OK else Status.FAILED, message)

    fun record(source: DetectionSource, status: Status, message: String? = null) {
        flows.getValue(source).value = Health(
            status = status,
            lastFetchMs = System.currentTimeMillis(),
            message = message
        )
    }

    /** Put back a state read earlier from [flowFor], for a note that was laid
     *  over a row and is now lifted. */
    fun restore(source: DetectionSource, health: Health) {
        flows.getValue(source).value = health
    }

    fun reset() {
        flows.values.forEach { it.value = Health() }
    }
}
