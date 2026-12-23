package org.soulstone.overwatch.ui

import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import org.soulstone.overwatch.find.Facing
import org.soulstone.overwatch.find.FindRules
import org.soulstone.overwatch.find.FindSession
import org.soulstone.overwatch.find.FindState
import org.soulstone.overwatch.find.FindWords
import org.soulstone.overwatch.find.SignalHunt
import org.soulstone.overwatch.fusion.DetectionEvent
import org.soulstone.overwatch.fusion.StatusLine

/** The one colour that means "that way". Not one of the threat colours, which say
 *  how bad something is, nor a map dot's. Darker on a light screen, where the bright
 *  one is hard to see outdoors. */
@Composable
private fun pointerColor(): Color =
    if (MaterialTheme.colorScheme.background.luminance() > 0.5f) Color(0xFF0284C7) else Color(0xFF38BDF8)

/**
 * Leads the way to one detection: an arrow and a distance when its position is
 * known, and what its signal gives away when it is only heard.
 */
@Composable
fun FindScreen(
    activity: ComponentActivity,
    first: DetectionEvent,
    ticking: Boolean,
    onTickingChange: (Boolean) -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val tickNow by rememberUpdatedState(ticking)
    val session = remember(first.source, first.key) {
        FindSession(activity.applicationContext, scope, first) { tickNow }
    }
    val view = LocalView.current
    DisposableEffect(session) {
        // The phone is turned about on purpose here. Rotating the screen with it would
        // start the session over in the middle of a turn, and a dimmed one would stop
        // the scan that delivers the readings.
        val orientation = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        view.keepScreenOn = true
        val watch = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> session.resume()
                Lifecycle.Event.ON_STOP -> session.pause()
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(watch)      // is told ON_START at once when started
        onDispose {
            activity.lifecycle.removeObserver(watch)
            session.pause()
            view.keepScreenOn = false
            activity.requestedOrientation = orientation
        }
    }

    val state by session.state.collectAsState()
    // Read while drawing only: it changes fifty times a second.
    val facing = session.facing.collectAsState()
    // On its side, as in a car's holder, the words go beside the dial: under it they
    // would be off the screen.
    val sideways = LocalWindowInfo.current.containerSize.let { it.width > it.height }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
            Text(
                text = "Find",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onBackground
            )
        }
        Text(
            text = FindWords.title(state.event),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
        )
        Spacer(Modifier.height(16.dp))

        val wait = state.minutesToGo
        if (wait != null) TooSoon(wait)
        else Finder(state, facing, sideways, ticking.takeIf { session.canTick }, onTickingChange)
        Spacer(Modifier.height(16.dp))
    }
}

/** For a tracker that has not stayed long enough: see [FindRules.tooSoon]. */
@Composable
private fun TooSoon(minutes: Int) {
    Spacer(Modifier.height(48.dp))
    Words(
        StatusLine(
            if (minutes == 1) "Not for another minute" else "Not for another $minutes minutes",
            listOf(
                "A tag away from its owner is often on something they lost. " +
                    "This opens once it has stayed with you for ten minutes in a row."
            )
        )
    )
}

@Composable
private fun Finder(
    state: FindState,
    facing: State<Float?>,
    sideways: Boolean,
    /** Null when the phone cannot vibrate, and there is nothing to switch. */
    ticking: Boolean?,
    onTickingChange: (Boolean) -> Unit
) {
    if (sideways) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Dial(state, facing, Modifier.padding(horizontal = 24.dp).size(DIAL_SIDEWAYS))
            Column(modifier = Modifier.weight(1f)) { Told(state, ticking, onTickingChange) }
        }
    } else {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Dial(state, facing, Modifier.size(DIAL))
        }
        Spacer(Modifier.height(12.dp))
        Told(state, ticking, onTickingChange)
    }
}

/** Everything but the dial: what is known in words, and the signal in numbers. */
@Composable
private fun Told(state: FindState, ticking: Boolean?, onTickingChange: (Boolean) -> Unit) {
    val pointed = state.facing
    val place = state.place
    if (state.placed) {
        val turn = if (pointed == null || place == null) null else Facing.turn(pointed, place.bearingDeg)
        // The headline is a distance and changes with every fix; what is worth being
        // told is the direction under it.
        Words(FindWords.forPlace(state.event, place, turn), speakHeadline = false)
    } else {
        Words(state.look?.let { FindWords.forSignal(it, pointed) } ?: StatusLine("Nothing to go by"))
    }
    val notes = buildList {
        if (!state.listed) add(FindWords.gone(state.placed))
        if (state.compass == FindState.Compass.NONE) add("This phone has no compass, so there is no arrow.")
        if (state.compass == FindState.Compass.POOR && state.placed) {
            add("The compass is unsure. Move the phone in a figure of eight.")
        }
        val look = state.look
        if (look != null && look.wifi && look.state == SignalHunt.State.SLOW && (look.everyMs ?: 0L) !in 1..QUICK_WIFI_MS) {
            // From Android 11 an app can see that the limit is off, and act on it.
            add(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "$WIFI_LIMIT $WIFI_TIP" else WIFI_LIMIT)
        }
    }
    notes.forEach {
        Spacer(Modifier.height(6.dp))
        Note(it)
    }

    state.look?.let { look ->
        Spacer(Modifier.height(20.dp))
        Meter(look)
        if (ticking == null) return@let
        Spacer(Modifier.height(12.dp))
        Row(
            // The row takes the tap, words and all, and is read out as one switch.
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = ticking, role = Role.Switch, onValueChange = onTickingChange)
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Vibrate faster as it gets stronger",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f)
            )
            Switch(checked = ticking, onCheckedChange = null)
        }
    }
}

/** Readings this close together are what the tip below would bring. */
private const val QUICK_WIFI_MS = 10_000L
private const val WIFI_LIMIT = "Android lets an app look for WiFi only four times in two minutes."
private const val WIFI_TIP =
    "Turning off \"Wi-Fi scan throttling\" in Developer options makes it every five seconds."

/** A headline and what it rests on. TalkBack reads one of them out whenever it
 *  changes, without being asked: whoever needs that is walking. */
@Composable
private fun Words(line: StatusLine, speakHeadline: Boolean = true) {
    val spoken = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = line.headline,
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.Center,
            modifier = if (speakHeadline) spoken else Modifier
        )
        line.details.forEachIndexed { i, text ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = text,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = if (!speakHeadline && i == 0) spoken else Modifier
            )
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 12.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
    )
}

/**
 * A dial with the phone at its centre and the way it points at the top. What is
 * drawn on it stays put in the world while the phone turns.
 *
 * With a position there is an arrow. With only a signal there is a bar for each
 * direction faced, longer where it was stronger, which shows the dent where the
 * body was in the way; and, once it can be told, the wedge the thing is in.
 */
@Composable
private fun Dial(state: FindState, facing: State<Float?>, modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val ring = MaterialTheme.colorScheme.surfaceVariant
    val pointer = pointerColor()
    val look = state.look
    // The words below say the same, and better.
    Canvas(modifier = modifier.clearAndSetSemantics { }) {
        val r = min(size.width, size.height) / 2
        val c = center
        drawCircle(ring, radius = r - 2.dp.toPx(), center = c, style = Stroke(2.dp.toPx()))
        // The way the phone points.
        val tip = Path().apply {
            moveTo(c.x, c.y - r + 4.dp.toPx())
            lineTo(c.x - 7.dp.toPx(), c.y - r + 16.dp.toPx())
            lineTo(c.x + 7.dp.toPx(), c.y - r + 16.dp.toPx())
            close()
        }
        drawPath(tip, ink)

        val pointed = facing.value
        if (pointed == null) return@Canvas
        val place = state.place
        if (state.placed) {
            if (place != null) {
                if (place.here) drawCircle(pointer, radius = r * 0.16f, center = c)
                else arrow(Facing.turn(pointed, place.bearingDeg), r * 0.72f, pointer)
            }
            return@Canvas
        }
        if (look == null) return@Canvas
        bars(look.around, pointed, r, ink)
        val bearing = look.bearingDeg
        val half = look.halfWidthDeg
        if (bearing != null && half != null) {
            val turn = Facing.turn(pointed, bearing)
            val inner = r * 0.86f
            drawArc(
                color = pointer.copy(alpha = 0.28f),
                startAngle = turn - half - 90f, sweepAngle = half * 2, useCenter = true,
                topLeft = Offset(c.x - inner, c.y - inner), size = Size(inner * 2, inner * 2)
            )
            if (half <= SignalHunt.VAGUE_DEG) arrow(turn, r * 0.56f, pointer)
        } else {
            (look.best?.bearingDeg ?: look.tryDeg)?.let { hint(Facing.turn(pointed, it), r, pointer) }
        }
    }
}

/** An arrow from the centre, [turn] degrees clockwise from the top. */
private fun DrawScope.arrow(turn: Float, length: Float, color: Color) = rotate(turn) {
    val w = length * 0.34f
    val shape = Path().apply {
        moveTo(center.x, center.y - length)
        lineTo(center.x + w, center.y + length * 0.42f)
        lineTo(center.x, center.y + length * 0.18f)
        lineTo(center.x - w, center.y + length * 0.42f)
        close()
    }
    drawPath(shape, color)
}

/** A small open mark at the edge: worth trying, no more than that. */
private fun DrawScope.hint(turn: Float, r: Float, color: Color) = rotate(turn) {
    drawCircle(
        color, radius = 7.dp.toPx(), center = Offset(center.x, center.y - r * 0.8f),
        style = Stroke(2.5f.dp.toPx())
    )
}

/** The signal in each direction faced here, as bars between two circles. Scaled to
 *  the strongest and the weakest of them, and to no less than [LEAST_SPAN] dB, so
 *  that a level signal does not look like a jagged one. */
private fun DrawScope.bars(around: FloatArray, pointed: Float, r: Float, ink: Color) {
    val heard = around.filter { !it.isNaN() }
    if (heard.isEmpty()) return
    val top = heard.max()
    val span = maxOf(LEAST_SPAN, top - heard.min())
    val from = r * 0.6f
    val room = r * 0.24f
    around.forEachIndexed { i, v ->
        val turn = Math.toRadians((((i + 0.5f) * 360f / around.size) - pointed).toDouble())
        val dx = sin(turn).toFloat(); val dy = -cos(turn).toFloat()
        val share = if (v.isNaN()) 0f else 1f - (top - v) / span
        val to = from + if (v.isNaN()) 2.dp.toPx() else 4.dp.toPx() + share * (room - 4.dp.toPx())
        drawLine(
            color = if (v.isNaN()) ink.copy(alpha = 0.25f) else ink.copy(alpha = 0.45f + 0.55f * share),
            start = Offset(center.x + dx * from, center.y + dy * from),
            end = Offset(center.x + dx * to, center.y + dy * to),
            strokeWidth = 7.dp.toPx(), cap = StrokeCap.Round
        )
    }
}

private val DIAL = 280.dp
private val DIAL_SIDEWAYS = 220.dp
private const val LEAST_SPAN = 12f

/** How strongly it is heard now, against how strongly it ever was. */
@Composable
private fun Meter(look: SignalHunt.Look) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val ink = MaterialTheme.colorScheme.onBackground
    val pointer = pointerColor()
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Canvas(modifier = Modifier.fillMaxWidth().height(14.dp).clearAndSetSemantics { }) {
            val mid = size.height / 2      // also the radius of the round ends
            fun at(dbm: Float) = mid + (size.width - size.height) *
                ((dbm - WEAKEST) / (STRONGEST - WEAKEST)).coerceIn(0f, 1f)
            drawLine(track, Offset(mid, mid), Offset(size.width - mid, mid), size.height, StrokeCap.Round)
            look.level?.let {
                val bar = if (look.quiet) pointer.copy(alpha = 0.35f) else pointer
                if (it > WEAKEST) drawLine(bar, Offset(mid, mid), Offset(at(it), mid), size.height, StrokeCap.Round)
            }
            look.strongest?.let {
                val x = at(it)
                drawLine(ink, Offset(x, -3.dp.toPx()), Offset(x, size.height + 3.dp.toPx()), 2.dp.toPx())
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = FindWords.numbers(look),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

private const val WEAKEST = -100f
private const val STRONGEST = -35f
