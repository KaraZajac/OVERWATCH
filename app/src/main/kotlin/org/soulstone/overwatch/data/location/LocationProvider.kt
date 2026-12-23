package org.soulstone.overwatch.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Wraps [FusedLocationProviderClient] and exposes the latest fix as a [StateFlow].
 *
 * Update cadence: 15 s desired, 5 s minimum, or every second while driving near
 * something mapped or with the Find screen open ([FixPace]); always at PRIORITY_HIGH_ACCURACY (the note on
 * [requestFor] says why not BALANCED).
 */
class LocationProvider(private val context: Context) {

    companion object {
        private const val TAG = "LocationProvider"
        private const val INTERVAL_MS = 15_000L
        private const val MIN_INTERVAL_MS = 5_000L
        private const val FAST_INTERVAL_MS = 1_000L
        /** A cached fix older than this does not start a scan; the first live
         *  one does, usually within seconds. */
        private const val SEED_MAX_AGE_MS = 2 * 60_000L
    }

    private val client: FusedLocationProviderClient by lazy {
        LocationServices.getFusedLocationProviderClient(context)
    }

    private val _location = MutableStateFlow<Location?>(null)
    val location: StateFlow<Location?> = _location.asStateFlow()

    // HIGH_ACCURACY, not BALANCED. Two reasons:
    //  - Proximity thresholds go down to 50 m (DeFlock's "very near" band).
    //    BALANCED resolves via wifi/cell to roughly a city block, which is
    //    coarser than the distances this app makes decisions at.
    //  - BALANCED asks Play services for the network provider and never
    //    escalates to GPS, so on a device with no usable wifi-scan geolocation
    //    (notably an emulator) the fused provider parks at ProviderRequest[OFF]
    //    and no fix is ever delivered — every location-driven source then sits
    //    at "no detections" forever.
    // GPS cost is minor next to the continuous SCAN_MODE_LOW_LATENCY BLE scan
    // this service already runs, and scanning is explicitly user-started.
    private fun requestFor(fast: Boolean): LocationRequest = LocationRequest.Builder(
        Priority.PRIORITY_HIGH_ACCURACY,
        if (fast) FAST_INTERVAL_MS else INTERVAL_MS
    )
        .setMinUpdateIntervalMillis(if (fast) FAST_INTERVAL_MS else MIN_INTERVAL_MS)
        .setWaitForAccurateLocation(false)
        .build()

    private val pace = FixPace(nowMs = { SystemClock.elapsedRealtime() })
    /** Whether the request that is out asks for the fast pace. */
    private var askedFast = false

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            if (!running) return
            val fix = result.lastLocation ?: return
            pace.onFix(if (fix.hasSpeed()) fix.speed else null)
            _location.value = fix
            keepPace()
        }
    }

    @Volatile private var running = false

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (running) return true
        if (!hasPermission()) {
            Log.w(TAG, "ACCESS_FINE_LOCATION not granted")
            return false
        }
        try {
            running = true
            pace.reset()
            askedFast = false
            client.requestLocationUpdates(requestFor(fast = false), callback, Looper.getMainLooper())
            // Seed with the cached lastLocation only if (a) we haven't already
            // received a fresh fix from requestLocationUpdates, (b) we're still
            // running by the time the listener fires and (c) it is recent.
            // Otherwise the listener can race and either overwrite a fresh fix
            // with a stale one or fire after stop(). (c) is new after v0.6.0: the
            // cached position can be hours old and a city away, and the first
            // polls go out the moment any fix exists. The paid Waze feed then
            // spent its one request on the wrong place and showed nothing for
            // the 4 minutes until its next.
            client.lastLocation.addOnSuccessListener { last ->
                if (running && last != null && _location.value == null && isRecent(last)) {
                    _location.value = last
                }
            }
            Log.i(TAG, "Location updates started")
            return true
        } catch (e: SecurityException) {
            running = false
            Log.e(TAG, "SecurityException starting location updates", e)
            return false
        }
    }

    private fun isRecent(fix: Location): Boolean {
        val ageMs = (SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos) / 1_000_000L
        return ageMs in 0..SEED_MAX_AGE_MS
    }

    /** Forget the fix that is held, for one too old to be where the phone is.
     *  The next one that arrives is published as usual. */
    fun withdrawFix() {
        _location.value = null
    }

    /** Ask for updates again, for when Location has been switched back on
     *  mid-scan. A request made before it went off is meant to carry on by
     *  itself; on the Android 16 emulator it did not (no GPS request was made
     *  again, and no fix came for the rest of the scan). */
    @SuppressLint("MissingPermission")
    fun rerequest() {
        if (!running || !hasPermission()) return
        try {
            client.removeLocationUpdates(callback)
            client.requestLocationUpdates(requestFor(askedFast), callback, Looper.getMainLooper())
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not ask for location updates again")
        }
    }

    /** A mapped camera or a police report has come within reach, or the last one
     *  has gone out of it. */
    fun setSomethingNear(near: Boolean) {
        pace.somethingNear = near
        keepPace()
    }

    /** The Find screen has been opened or closed. */
    fun setFollowing(following: Boolean) {
        pace.following = following
        keepPace()
    }

    /** Ask for the pace that is wanted now, if that is not the one asked for. Run
     *  at every fix and, since a car parked underground gets none, from the
     *  service's own clock too. */
    @SuppressLint("MissingPermission")
    fun keepPace() {
        val fast = pace.fast()
        if (!running || fast == askedFast || !hasPermission()) return
        try {
            // The same callback, so this takes the place of the request that is out.
            client.requestLocationUpdates(requestFor(fast), callback, Looper.getMainLooper())
            askedFast = fast
            Log.i(TAG, "Location updates every ${if (fast) FAST_INTERVAL_MS else INTERVAL_MS} ms")
        } catch (e: SecurityException) {
            Log.w(TAG, "Could not change the pace of location updates")
        }
    }

    fun stop() {
        if (!running) return
        client.removeLocationUpdates(callback)
        running = false
        _location.value = null
        Log.i(TAG, "Location updates stopped")
    }
}
