package org.soulstone.overwatch.find

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Works out which way a transmitter lies from how strongly it is heard.
 *
 * A phone has no direction-finding antenna. What it has is a person holding it,
 * and a body takes 10 to 15 dB off a 2.4 GHz signal that comes from behind it.
 * So the level says something about direction twice over: it falls when the back
 * is turned to the transmitter, and it rises on the way there. Turning once on
 * the spot is the first of these alone (Borealis, MobiCom 2011, found access
 * points that way to within 30 degrees in the open four times in five, 50 to 65
 * among buildings).
 *
 * Every reading is kept with where it was taken and which way the person faced,
 * and all of them are held against every place the transmitter could be: 60
 * directions by 11 distances. For each place the readings are compared with what
 * they should have been, and how well they agree is how likely it is. The answer
 * is the narrowest wedge of directions that holds [Model.mass] of that.
 *
 * Three things matter more than the formula:
 *
 *  - **The whole walk counts, not the last few readings.** In Snatcher (CCS 2026),
 *    which found Bluetooth devices with a stock Android phone, judging by the last
 *    metres alone took the finds at 30 m from 90% down to 40%.
 *  - **Fading is not noise.** Standing still for a minute gives a hundred readings
 *    of the same wrong level, not a hundred opinions. Readings are pooled by place
 *    and direction, and the pools are treated as related to their neighbours
 *    ([Model.placeM], [Model.turnDeg]), so certainty comes only from moving.
 *  - **Silence is a reading.** From 30 m a small transmitter is heard facing it and
 *    not heard at all with the back turned. A packet that was due and did not come
 *    is entered as a very weak one.
 *
 * It keeps what it is told in memory and nowhere else. Not thread-safe: [pose],
 * [hear] and [evidence] belong to one thread, [solve] can run on any.
 */
class SourceFinder(private val model: Model = Model()) {

    /** What is assumed about signals, devices and people. */
    data class Model(
        /** How far a level strays from the rule at a given place and direction. A
         *  little more than is measured outdoors: with 6 the wedge held the device in
         *  72% of simulated moments and claimed 80, with 7 it was 76. */
        val fadingDb: Double = 7.0,
        /** How far one reading strays from the next with nothing moving. */
        val jitterDb: Double = 4.0,
        val bodyDb: Double = 11.0,
        /** The level one metre away, and how far devices differ in it. */
        val nearDb: Double = -54.0,
        val nearSpreadDb: Double = 9.0,
        /** Fading is much the same within this distance, and this much of a turn. */
        val placeM: Double = 8.0,
        val turnM: Double = 5.0,
        val turnDeg: Double = 45.0,
        /** What a reading loses in worth over two minutes: the thing may have moved.
         *  Twice what was first tried costs nothing with something that stays put, and
         *  makes the arrow truer with something that is carried about. */
        val ageDb: Double = 20.0,
        /** What it loses in ten metres of walking: steps are counted, not measured,
         *  so where it was taken is known less and less well. */
        val driftDb: Double = 3.0,
        /** What one missed packet counts as, and how loosely: about where a phone
         *  hears half of them. Several missed in a row count as weaker, see
         *  [silentLevel]. */
        val silentDb: Double = -91.0,
        val silentSpreadDb: Double = 5.0,
        /** A phone also goes deaf for reasons of its own: a Wi-Fi scan, a crowded band.
         *  A silence between strong packets is that and not the body, which takes no
         *  more than it takes. So it counts for less, by this many dB of doubt for each
         *  dB the packets either side of it were above [gapFromDb]. */
        val gapDoubt: Double = 2.5,
        val gapFromDb: Double = -84.0,
        /** How well a person points: the phone is not square to the chest, nor the
         *  chest square to the walk. No answer is given as better than this. */
        val pointingDeg: Double = 18.0,
        /** How often the signal misleads altogether: a wall throws it back, and the
         *  strong side is the wrong one. That share is spread over every direction. */
        val stray: Double = 0.1,
        /** How much of the likelihood the wedge holds. */
        val mass: Double = 0.8,
        val maxPools: Int = 72
    )

    /** Which way, and how sure. Bearings are in the frame [pose] was given. */
    class Guess(
        val bearingDeg: Float,
        /** Half the wedge's width. 180 when it could be anywhere. */
        val halfWidthDeg: Float,
        /** The single likeliest direction: where to try when the wedge is too wide. */
        val likeliestDeg: Float,
        /** How likely it is nearer to here than to where the person was some metres
         *  of walking ago, or null when they have not walked. */
        val closer: Float?
    )

    /** Readings taken at about the same place, facing about the same way. */
    private class Pool(
        var n: Int, var level: Double, var x: Double, var y: Double, var sin: Double, var cos: Double,
        val faced: Boolean, val heard: Boolean, var atMs: Long, var walked: Double,
        /** For a silent one: which silence it was last part of, and the doubt about it. */
        var gap: Int, var doubt: Double
    ) {
        fun copy() = Pool(n, level, x, y, sin, cos, faced, heard, atMs, walked, gap, doubt)
    }

    private data class Key(val cx: Int, val cy: Int, val sector: Int, val heard: Boolean)

    private val pools = HashMap<Key, Pool>()
    private val gaps = ArrayDeque<Long>()
    private var lastHeardMs: Long? = null
    private var level = 0.0
    private var silences = 0
    /** The weakest it has been heard. Phones differ in what they can hear, and
     *  silence has to mean less than that. */
    private var weakest = 0

    // Where the person was and which way they faced, for placing a packet that did
    // not come. Two minutes at five a second.
    private val poseT = LongArray(POSES)
    private val poseX = DoubleArray(POSES)
    private val poseY = DoubleArray(POSES)
    private val poseF = DoubleArray(POSES)          // NaN: not known
    private val poseWalk = DoubleArray(POSES)       // metres walked up to then
    private var poses = 0                           // how many were ever written

    /** Where the person is, in metres on any fixed grid (x east, y north), and which
     *  way they face, or null when that says nothing (in a car, or no sensor). */
    fun pose(atMs: Long, x: Double, y: Double, facingDeg: Float?) {
        if (poses > 0) {
            val last = (poses - 1) % POSES
            val moved = hypot(x - poseX[last], y - poseY[last])
            // The newest entry is always the present; entries are spaced apart.
            if (poses > 1 && atMs - poseT[(poses - 2) % POSES] < POSE_EVERY_MS) {
                write(last, atMs, x, y, facingDeg, poseWalk[last] + moved)
                return
            }
            write(poses % POSES, atMs, x, y, facingDeg, poseWalk[last] + moved)
        } else {
            write(0, atMs, x, y, facingDeg, 0.0)
        }
        poses++
    }

    private fun write(i: Int, atMs: Long, x: Double, y: Double, facingDeg: Float?, walked: Double) {
        poseT[i] = atMs; poseX[i] = x; poseY[i] = y
        poseF[i] = facingDeg?.toDouble() ?: Double.NaN
        poseWalk[i] = walked
    }

    /** It was heard, at [rssi] dBm. */
    fun hear(rssi: Int, atMs: Long) {
        if (poses == 0) return
        lastHeardMs?.let { last ->
            silence(pools, last, atMs, after = rssi)
            gaps.addLast(atMs - last)
            if (gaps.size > GAPS) gaps.removeFirst()
        }
        level = if (lastHeardMs == null) rssi.toDouble() else level + 0.35 * (rssi - level)
        lastHeardMs = atMs
        weakest = min(weakest, rssi)
        add(pools, rssi.toDouble(), atMs, indexAt(atMs))
    }

    fun clear() {
        pools.clear(); gaps.clear(); lastHeardMs = null; weakest = 0; poses = 0
    }

    /** Forget what was learnt more than [metres] from here, or with 0 all of it: the
     *  thing has moved along, and where it was then says nothing now. How often it
     *  transmits is still known. */
    fun keepOnlyNear(metres: Double) {
        if (poses == 0) return
        val i = (poses - 1) % POSES
        pools.values.removeAll { metres <= 0 || hypot(it.x - poseX[i], it.y - poseY[i]) > metres }
    }

    /** How often it transmits, as far as it has been heard to: the short end of the
     *  gaps between readings, since a long one is a packet lost. Null until known. */
    fun intervalMs(): Long? =
        if (gaps.size < 3) null else gaps.sorted()[gaps.size / 4]

    /** How strongly it was heard in each [sectors]th of a turn, from about here:
     *  dBm, the silent level where it was due and not heard, NaN where nobody has
     *  faced yet or the phone was deaf. What the screen draws around the person. */
    fun around(sectors: Int): FloatArray {
        val sum = DoubleArray(sectors); val n = DoubleArray(sectors)
        if (poses > 0) {
            val i = (poses - 1) % POSES
            for (p in pools.values) {
                if (!p.faced || p.doubt > DEAF_DB || hypot(p.x - poseX[i], p.y - poseY[i]) > AROUND_M) continue
                val s = (mod360(Math.toDegrees(kotlin.math.atan2(p.sin, p.cos))) / 360.0 * sectors).toInt() % sectors
                sum[s] += p.level * p.n; n[s] += p.n.toDouble()
            }
        }
        return FloatArray(sectors) { if (n[it] == 0.0) Float.NaN else (sum[it] / n[it]).toFloat() }
    }

    /** Enter the packets that were due between two times and did not come. [after] is
     *  the reading that ended it, or null while it lasts. */
    private fun silence(into: HashMap<Key, Pool>, fromMs: Long, toMs: Long, after: Int?) {
        val every = intervalMs()?.coerceAtLeast(MIN_INTERVAL_MS) ?: return
        val ended = after != null
        val ratio = (toMs - fromMs).toDouble() / every
        val missed = if (ended) ratio.roundToInt() - 1 else (ratio - 0.4).toInt()
        // One packet in ten is lost at any strength. A single miss from something
        // heard well says nothing.
        if (missed < 1 || (missed == 1 && level > SURE_DB)) return
        val step = if (ended) (toMs - fromMs).toDouble() / (missed + 1) else every.toDouble()
        val beside = if (after == null) level else (level + after) / 2
        val doubt = model.gapDoubt * max(0.0, beside - model.gapFromDb)
        silences++
        for (k in max(1, missed - MAX_MISSED + 1)..missed) {
            val at = fromMs + (k * step).toLong()
            add(into, silentLevel(missed), at, indexAt(at), silences, doubt)
        }
    }

    /** What [inARow] packets missed one after the other say of the level meanwhile.
     *  One in two gets through near the limit of hearing, so one miss puts it about
     *  there; six in a row, some way under. */
    private fun silentLevel(inARow: Int): Double =
        min(model.silentDb, weakest + 1.0) - min(6.5, 2.5 * ln(inARow.toDouble()) / ln(2.0))

    private fun add(into: HashMap<Key, Pool>, value: Double, atMs: Long, pose: Int, gap: Int = 0, doubt: Double = 0.0) {
        val heard = gap == 0
        val x = poseX[pose]; val y = poseY[pose]; val f = poseF[pose]
        val faced = !f.isNaN()
        val rad = if (faced) Math.toRadians(f) else 0.0
        val s = if (faced) sin(rad) else 0.0
        val c = if (faced) cos(rad) else 0.0
        val sector = if (faced) floor(mod360(f) / SECTOR_DEG).toInt() else -1
        val key = Key(floor(x / CELL_M).toInt(), floor(y / CELL_M).toInt(), sector, heard)
        val p = into[key]
        if (p == null) {
            into[key] = Pool(1, value, x, y, s, c, faced, heard, atMs, poseWalk[pose], gap, doubt)
        } else {
            // Kept to the last twenty or so, so a pool follows a change.
            p.n = min(p.n + 1, 20)
            p.level += (value - p.level) / p.n
            p.x += (x - p.x) / p.n; p.y += (y - p.y) / p.n
            p.sin += (s - p.sin) / p.n; p.cos += (c - p.cos) / p.n
            p.atMs = atMs; p.walked = poseWalk[pose]
            p.gap = gap; p.doubt += (doubt - p.doubt) / p.n
        }
        if (into.size > model.maxPools) {
            into.entries.minByOrNull { it.value.atMs }?.let { into.remove(it.key) }
        }
    }

    /** The pose at, or the first after, a time. */
    private fun indexAt(atMs: Long): Int {
        var lo = max(0, poses - POSES); var hi = poses - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (poseT[mid % POSES] < atMs) lo = mid + 1 else hi = mid
        }
        return lo % POSES
    }

    /** What is known at [atMs], frozen, for [solve]. Null when it is too little to
     *  say anything from. */
    fun evidence(atMs: Long): Evidence? {
        if (poses == 0) return null
        val all = HashMap<Key, Pool>(pools.size * 2)
        for ((k, p) in pools) all[k] = p.copy()
        lastHeardMs?.let { silence(all, it, atMs, after = null) }
        if (all.size < MIN_POOLS || all.keys.none { it.heard }) return null
        val here = (poses - 1) % POSES
        // Where the person was LOOK_BACK_M of walking ago, if that was lately.
        var back = -1
        val oldest = max(0, poses - POSES)
        for (i in poses - 1 downTo oldest) {
            val j = i % POSES
            if (atMs - poseT[j] > LOOK_BACK_MS) break
            if (poseWalk[here] - poseWalk[j] >= LOOK_BACK_M) { back = j; break }
        }
        return Evidence(
            model, all.values.map { p ->
                doubleArrayOf(
                    p.n.toDouble(), p.level, p.x, p.y, p.sin, p.cos,
                    if (p.faced) 1.0 else 0.0, if (p.heard) 1.0 else 0.0, (atMs - p.atMs) / 1000.0,
                    poseWalk[here] - p.walked, p.gap.toDouble(), p.doubt
                )
            },
            poseX[here], poseY[here],
            if (back < 0) null else doubleArrayOf(poseX[back], poseY[back])
        )
    }

    /** See [evidence]. */
    class Evidence internal constructor(
        internal val model: Model,
        internal val pools: List<DoubleArray>,
        internal val x: Double, internal val y: Double,
        internal val before: DoubleArray?
    )

    companion object {
        private const val POSES = 600
        private const val POSE_EVERY_MS = 200L
        private const val GAPS = 24
        private const val MIN_POOLS = 4
        private const val MAX_MISSED = 40
        private const val MIN_INTERVAL_MS = 100L
        private const val SURE_DB = -78.0
        private const val CELL_M = 2.0
        private const val SECTOR_DEG = 15.0
        private const val AROUND_M = 5.0
        /** A silence this doubtful is not drawn: see [Model.gapDoubt]. */
        private const val DEAF_DB = 10.0
        private const val LOOK_BACK_M = 8.0
        private const val LOOK_BACK_MS = 45_000L

        private const val DIRECTIONS = 60
        private const val STEP_DEG = 360.0 / DIRECTIONS
        private val DISTANCES = doubleArrayOf(1.5, 2.5, 4.0, 6.0, 9.0, 13.0, 19.0, 28.0, 41.0, 60.0, 88.0)
        /** How fast the level falls with distance: 2 is open air, more is clutter. */
        private val EXPONENTS = doubleArrayOf(2.0, 2.6, 3.2)

        /** Ten times the logarithm to base ten of the root of a square. */
        private val TEN_LOG_ROOT = 5.0 / ln(10.0)
        /** How much of the body's shadow falls on the phone, by the cosine of the
         *  angle between the way faced and the transmitter: none in front, half at
         *  135 degrees, all of it behind. */
        private const val SHADOW_STEPS = 512
        private val SHADOW = DoubleArray(SHADOW_STEPS + 1) {
            1.0 / (1.0 + exp((it * 2.0 / SHADOW_STEPS - 1.0 + 0.707) * 8.5))
        }

        internal fun mod360(deg: Double): Double = ((deg % 360.0) + 360.0) % 360.0

        /** Hold the evidence against every place the transmitter could be. */
        fun solve(ev: Evidence): Guess {
            val m = ev.model
            val n = ev.pools.size
            val r = DoubleArray(n) { ev.pools[it][1] }
            val x = DoubleArray(n) { ev.pools[it][2] }
            val y = DoubleArray(n) { ev.pools[it][3] }
            val s = DoubleArray(n); val c = DoubleArray(n)
            for (i in 0 until n) {
                val len = hypot(ev.pools[i][4], ev.pools[i][5]).coerceAtLeast(1e-6)
                s[i] = ev.pools[i][4] / len; c[i] = ev.pools[i][5] / len
            }
            val faced = BooleanArray(n) { ev.pools[it][6] > 0 }

            // How the pools' errors go together, and the triangle that undoes it.
            val k = Array(n) { DoubleArray(n) }
            val turnRad = Math.toRadians(m.turnDeg)
            for (i in 0 until n) for (j in 0..i) {
                val d = hypot(x[i] - x[j], y[i] - y[j])
                val turn = if (faced[i] && faced[j]) {
                    kotlin.math.acos((s[i] * s[j] + c[i] * c[j]).coerceIn(-1.0, 1.0))
                } else 0.0
                k[i][j] = m.fadingDb * m.fadingDb * 0.5 * (
                    exp(-d / m.placeM) +
                        exp(-0.5 * (d / m.turnM).pow(2) - 0.5 * (turn / turnRad).pow(2))
                    )
                // One deaf moment is one mistake, whichever ways were faced during it.
                if (ev.pools[i][10] > 0 && ev.pools[i][10] == ev.pools[j][10]) k[i][j] += ev.pools[i][11] * ev.pools[j][11]
            }
            for (i in 0 until n) {
                val p = ev.pools[i]
                val own = if (p[7] > 0) m.jitterDb * m.jitterDb / p[0]
                    else m.silentSpreadDb * m.silentSpreadDb
                k[i][i] += own + (m.ageDb * p[8] / 120.0).pow(2) + (m.driftDb * p[9] / 10.0).pow(2)
            }
            val u = undo(k)
            val one = DoubleArray(n)
            for (i in 0 until n) for (j in 0..i) one[i] += u[at(i, j)]
            val prior = 1.0 / (m.nearSpreadDb * m.nearSpreadDb)
            val a = one.sumOf { it * it } + prior

            // The one part that costs: every pool against every place, about 50,000
            // pairs. The logarithm is taken of the squared distance, and the body's
            // shadow comes from a table.
            val logp = DoubleArray(DIRECTIONS * DISTANCES.size)
            val e = DoubleArray(n); val l = DoubleArray(n)
            var top = Double.NEGATIVE_INFINITY
            for (di in 0 until DIRECTIONS) {
                val b = Math.toRadians(di * STEP_DEG); val sb = sin(b); val cb = cos(b)
                for (ri in DISTANCES.indices) {
                    val gx = ev.x + DISTANCES[ri] * sb; val gy = ev.y + DISTANCES[ri] * cb
                    for (i in 0 until n) {
                        val dx = gx - x[i]; val dy = gy - y[i]; val dd = dx * dx + dy * dy
                        l[i] = if (dd > 1.0) TEN_LOG_ROOT * ln(dd) else 0.0
                        e[i] = r[i]
                        if (faced[i]) {
                            val ahead = (dx * s[i] + dy * c[i]) / sqrt(max(dd, 0.09))
                            e[i] += m.bodyDb * SHADOW[((ahead + 1.0) * SHADOW_STEPS / 2).toInt()]
                        }
                    }
                    var ee = 0.0; var el = 0.0; var ll = 0.0; var e1 = 0.0; var l1 = 0.0
                    var q = 0
                    for (i in 0 until n) {
                        var we = 0.0; var wl = 0.0
                        for (j in 0..i) { we += u[q] * e[j]; wl += u[q] * l[j]; q++ }
                        ee += we * we; el += we * wl; ll += wl * wl
                        e1 += we * one[i]; l1 += wl * one[i]
                    }
                    // The level at one metre is not known, only what is usual: it is
                    // summed out, and so are the exponents.
                    var sum = Double.NEGATIVE_INFINITY
                    for (g in EXPONENTS) {
                        val fit = ee + 2 * g * el + g * g * ll
                        val z = e1 + g * l1 + m.nearDb * prior
                        sum = logAdd(sum, -0.5 * (fit - z * z / a))
                    }
                    logp[di * DISTANCES.size + ri] = sum
                    if (sum > top) top = sum
                }
            }

            val dir = DoubleArray(DIRECTIONS)
            var total = 0.0; var nearer = 0.0
            for (di in 0 until DIRECTIONS) {
                val b = Math.toRadians(di * STEP_DEG)
                for (ri in DISTANCES.indices) {
                    val p = exp(logp[di * DISTANCES.size + ri] - top)
                    dir[di] += p; total += p
                    if (ev.before != null) {
                        val gx = ev.x + DISTANCES[ri] * sin(b); val gy = ev.y + DISTANCES[ri] * cos(b)
                        if (DISTANCES[ri] < hypot(gx - ev.before[0], gy - ev.before[1])) nearer += p
                    }
                }
            }
            for (i in dir.indices) dir[i] = (1 - m.stray) * dir[i] / total + m.stray / DIRECTIONS
            val (middle, half) = wedge(dir, m.mass)
            return Guess(
                bearingDeg = middle.toFloat(),
                halfWidthDeg = min(180.0, hypot(half, m.pointingDeg)).toFloat(),
                likeliestDeg = (dir.indices.maxByOrNull { dir[it] }!! * STEP_DEG).toFloat(),
                closer = if (ev.before == null) null else (nearer / total).toFloat()
            )
        }

        /** The narrowest run of directions holding [mass]: its middle and half its width. */
        private fun wedge(dir: DoubleArray, mass: Double): Pair<Double, Double> {
            val n = dir.size
            for (w in 1..n) {
                var sum = 0.0
                for (i in 0 until w) sum += dir[i]
                var best = sum; var at = 0
                for (i in 1 until n) {
                    sum += dir[(i + w - 1) % n] - dir[i - 1]
                    if (sum > best) { best = sum; at = i }
                }
                if (best >= mass) return mod360((at + (w - 1) / 2.0) * STEP_DEG) to w * STEP_DEG / 2
            }
            return 0.0 to 180.0
        }

        private fun logAdd(a: Double, b: Double): Double {
            if (a == Double.NEGATIVE_INFINITY) return b
            val hi = max(a, b)
            return hi + ln(1.0 + exp(-abs(a - b)))
        }

        /** Where row i, column j of a lower triangle is, stored row after row. */
        private fun at(i: Int, j: Int) = i * (i + 1) / 2 + j

        /** The inverse of the Cholesky factor of a positive-definite matrix, given as
         *  its lower half: applied to a set of errors it leaves them unrelated and of
         *  size one. */
        private fun undo(k: Array<DoubleArray>): DoubleArray {
            val n = k.size
            val l = DoubleArray(at(n, 0)); val u = DoubleArray(at(n, 0))
            for (i in 0 until n) for (j in 0..i) {
                var v = k[i][j]
                for (q in 0 until j) v -= l[at(i, q)] * l[at(j, q)]
                l[at(i, j)] = if (i == j) sqrt(max(v, 1e-9)) else v / l[at(j, j)]
            }
            for (j in 0 until n) {
                u[at(j, j)] = 1.0 / l[at(j, j)]
                for (i in j + 1 until n) {
                    var v = 0.0
                    for (q in j until i) v -= l[at(i, q)] * u[at(q, j)]
                    u[at(i, j)] = v / l[at(i, i)]
                }
            }
            return u
        }
    }
}
