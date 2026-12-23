package org.soulstone.overwatch.find

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.location.Location
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Display
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.soulstone.overwatch.fusion.DetectionEvent
import org.soulstone.overwatch.fusion.DetectionSource
import org.soulstone.overwatch.service.DetectionService

/** What the Find screen shows, apart from the way the phone points, which changes
 *  far more often: see [FindSession.facing]. */
class FindState(
    /** The detection as it is now, or as it last was. */
    val event: DetectionEvent,
    /** Whether the scan still has it. */
    val listed: Boolean,
    /** It has a position, and this scan uses the phone's own: the arrow can be used. */
    val placed: Boolean,
    /** Where it is from here; null until there is a fix. */
    val place: Place?,
    /** What its signal says; null when it has none to follow. */
    val look: SignalHunt.Look?,
    val compass: Compass,
    /** [FindSession.facing] at the time, for the words: they need not be worked out
     *  again at every movement of the hand. */
    val facing: Float?,
    /** Minutes until a tracker may be followed, or null when it may. */
    val minutesToGo: Int?
) {
    enum class Compass { OK, POOR, NONE }
}

/**
 * Runs while the Find screen is in front: the sensors that tell which way the phone
 * points and when a step is taken, the readings of the one device ([Finding]), and
 * the sums that turn both into a direction. [resume] and [pause] go with the screen.
 *
 * Everything it learns stays in this object and goes with it.
 */
class FindSession(
    private val context: Context,
    private val scope: CoroutineScope,
    first: DetectionEvent,
    /** Whether to tick with the signal. Read before each tick. */
    private val ticking: () -> Boolean
) : SensorEventListener {

    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotation: Sensor? = sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val magnet: Sensor? = sensors?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val force: Sensor? = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var hunt = newHunt(first)
    private var steps = StepCounter()
    private var event = first
    private var listed = true
    private var fix: Location? = null
    /** Magnetic north to true north, once a position is known. */
    private var declination = 0f
    private var magnetPoor = false
    private var quarterTurns = 0
    private var pausedAtMs = 0L
    private var look: SignalHunt.Look? = null

    private val _facing = MutableStateFlow<Float?>(null)
    /** The way the phone points, in degrees from true north, up to fifty times a
     *  second. In a vehicle, the way that is going. */
    val facing: StateFlow<Float?> = _facing.asStateFlow()

    private val _state = MutableStateFlow(now(SystemClock.elapsedRealtime()))
    val state: StateFlow<FindState> = _state.asStateFlow()

    private var jobs: List<Job> = emptyList()

    fun resume() {
        if (jobs.isNotEmpty()) return
        val at = SystemClock.elapsedRealtime()
        // Away for a while, the person has been walking uncounted, and what was
        // learnt belongs to places that can no longer be told.
        if (pausedAtMs != 0L && at - pausedAtMs > STALE_MS) { hunt = newHunt(event); steps = StepCounter() }
        quarterTurns = screenTurn()
        if (!FindRules.tooSoon(event)) listen()
        jobs = listOf(
            scope.launch { Finding.readings.collect(::onReading) },
            scope.launch { DetectionService.store.events.collect(::onEvents) },
            scope.launch { DetectionService.location.collect(::onFix) },
            scope.launch { while (true) { refresh(); delay(REFRESH_MS) } },
            scope.launch { while (true) { delay(SOLVE_MS); solve() } },
            scope.launch { tick() }
        )
    }

    /** The sensors, and through [Finding] the scanners and a position every second.
     *  Not before a tracker may be followed: there is nothing to do with them. */
    private fun listen() {
        Finding.follow(event)
        rotation?.let { sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        force?.let { sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        magnet?.let { sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    fun pause() {
        if (jobs.isEmpty()) return
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        sensors?.unregisterListener(this)
        Finding.stop()
        pausedAtMs = SystemClock.elapsedRealtime()
    }

    private fun newHunt(e: DetectionEvent) = SignalHunt(wifi = e.source == DetectionSource.WIFI)

    private fun onReading(r: Finding.Reading) {
        if (!hunt.hear(r.rssi, r.wifi, r.atMs)) return
        // Heard once in half a minute, a steady ticking would be about the past. One
        // tick says there is a new reading, and that it is time to move on.
        if (look?.state == SignalHunt.State.SLOW && ticking()) vibrate()
    }

    private fun onEvents(events: List<DetectionEvent>) {
        val live = events.firstOrNull { it.source == event.source && it.key == event.key }
        listed = live != null
        if (live == null) return
        val was = event
        event = live
        // A tracker that has now stayed long enough is followed from here on.
        if (FindRules.tooSoon(was) && !FindRules.tooSoon(live)) listen()
    }

    private fun onFix(new: Location?) {
        fix = new
        if (new == null) return
        declination = GeomagneticField(
            new.latitude.toFloat(), new.longitude.toFloat(), new.altitude.toFloat(), System.currentTimeMillis()
        ).declination
        hunt.track.fix(
            new.latitude, new.longitude, if (new.hasSpeed()) new.speed else null, SystemClock.elapsedRealtime()
        )
    }

    override fun onSensorChanged(e: SensorEvent) {
        val at = SystemClock.elapsedRealtime()
        when (e.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR -> {
                // Held so that it cannot be told, it stays as it was.
                val magnetic = Facing.of(e.values, quarterTurns) ?: return
                _facing.value = course(at) ?: SourceFinder.mod360((magnetic + declination).toDouble()).toFloat()
            }
            Sensor.TYPE_ACCELEROMETER -> {
                val n = steps.sample(e.values[0], e.values[1], e.values[2], at)
                if (n > 0) hunt.track.steps(n, _facing.value, at)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        if (sensor.type == Sensor.TYPE_MAGNETIC_FIELD) {
            magnetPoor = accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE ||
                accuracy == SensorManager.SENSOR_STATUS_ACCURACY_LOW
        }
    }

    /** The way a vehicle is going. A compass inside one reads the car. */
    private fun course(atMs: Long): Float? =
        fix?.takeIf { hunt.track.riding(atMs) && it.hasBearing() }?.bearing

    private fun refresh() {
        val at = SystemClock.elapsedRealtime()
        course(at)?.let { _facing.value = it }
        hunt.pose(_facing.value, at)
        _state.value = now(at)
    }

    private suspend fun solve() {
        val at = SystemClock.elapsedRealtime()
        val from = hunt
        val evidence = from.evidence(at) ?: return
        val guess = withContext(Dispatchers.Default) { SourceFinder.solve(evidence) }
        if (from === hunt) hunt.answer(guess, SystemClock.elapsedRealtime())
    }

    private fun now(at: Long): FindState {
        val soon = FindRules.tooSoon(event)
        val placed = event.hasGeo && DetectionService.locating.value
        val seen = if (soon || FindRules.signalKey(event) == null) null else hunt.look(at)
        look = seen
        return FindState(
            event = event,
            listed = listed,
            placed = placed,
            place = if (placed) place(at) else null,
            look = seen,
            compass = when {
                rotation == null -> FindState.Compass.NONE
                magnetPoor -> FindState.Compass.POOR
                else -> FindState.Compass.OK
            },
            facing = _facing.value.takeIf { rotation != null || hunt.track.riding(at) },
            minutesToGo = if (soon) FindRules.minutesToGo(event) else null
        )
    }

    private fun place(at: Long): Place? {
        val here = fix ?: return null
        val lat = event.lat ?: return null
        val lon = event.lon ?: return null
        val motion = event.motion
        val (toLat, toLon) = motion?.from(lat, lon, at) ?: (lat to lon)
        val out = FloatArray(2)
        Location.distanceBetween(here.latitude, here.longitude, toLat, toLon, out)
        return Place(
            metres = out[0],
            bearingDeg = SourceFinder.mod360(out[1].toDouble()).toFloat(),
            accuracyM = if (here.hasAccuracy()) here.accuracy else 0f,
            ageMs = when {
                motion != null -> at - motion.atMs
                event.key.startsWith("rid:") -> at - event.timestampMs
                else -> null
            },
            fixAgeMs = at - here.elapsedRealtimeNanos / 1_000_000L
        )
    }

    /** Ticks that come faster as the signal grows, so that nobody has to walk with
     *  their eyes on a screen. They stop when it falls silent, and when it is coming
     *  along, which leaves nothing to walk to. */
    private suspend fun tick() {
        while (true) {
            val level = look?.takeIf { !it.quiet && it.state in TICKING }?.level
            if (level == null || !ticking()) { delay(IDLE_MS); continue }
            vibrate()
            delay(tickEveryMs(level))
        }
    }

    private fun vibrate() {
        val v = vibrator ?: return
        if (SystemClock.elapsedRealtime() - DetectionService.lastAlertMs < AFTER_ALERT_MS) return
        val effect = VibrationEffect.createOneShot(TICK_MS, VibrationEffect.DEFAULT_AMPLITUDE)
        // Marked as of less weight than an alert, which newer versions go by when the
        // two meet.
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_MEDIA))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build())
            }
        } catch (_: Exception) { }
    }

    private val vibrator: Vibrator? by lazy {
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        })?.takeIf { it.hasVibrator() }
    }

    /** Whether there is anything to switch: a tablet may have no vibrator. */
    val canTick: Boolean get() = vibrator != null

    private fun screenTurn(): Int =
        (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 0

    companion object {
        private const val REFRESH_MS = 200L
        private const val SOLVE_MS = 1_000L
        private const val STALE_MS = 20_000L
        private const val IDLE_MS = 300L
        private const val TICK_MS = 25L
        private const val AFTER_ALERT_MS = 2_000L
        private val TICKING = setOf(
            SignalHunt.State.TURN, SignalHunt.State.POINTING, SignalHunt.State.UNCLEAR, SignalHunt.State.VERY_CLOSE
        )

        /** From one tick in a second and a half at the edge of hearing to seven a
         *  second beside it. */
        internal fun tickEveryMs(level: Float): Long {
            val near = ((level + 95f) / 45f).coerceIn(0f, 1f)
            return (1_500.0 * (140.0 / 1_500.0).pow(near.toDouble())).toLong()
        }
    }
}
