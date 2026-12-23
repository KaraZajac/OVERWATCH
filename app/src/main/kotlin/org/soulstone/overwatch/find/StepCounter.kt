package org.soulstone.overwatch.find

import kotlin.math.sqrt

/**
 * Counts steps from the accelerometer.
 *
 * Android has a step sensor, but from Android 10 it needs the "physical activity"
 * permission, which is a lot to ask for a screen that is open for two minutes. The
 * accelerometer needs none. A walk shows in it as a rise and a fall of the total
 * force, once a step, whichever way up the phone is.
 *
 * A step is a rise through [UP] after a fall through [DOWN], no sooner than
 * [MIN_STEP_MS] after the last. Four in a row at a walking rhythm make a walk, and
 * are then counted together; fewer are somebody handling the phone.
 */
class StepCounter {
    private var gravity = Double.NaN
    private var smooth = 0.0
    private var lastMs = 0L
    private var armed = false
    private var lastStepMs = 0L
    private var inARow = 0

    /** One sample, in m/s². Returns how many steps it adds: usually 0, 1 at a step,
     *  4 when a walk has just been recognised. */
    fun sample(x: Float, y: Float, z: Float, atMs: Long): Int {
        val force = sqrt((x * x + y * y + z * z).toDouble())
        val dt = (atMs - lastMs) / 1000.0
        if (gravity.isNaN() || dt <= 0.0 || dt > 0.5) {
            if (gravity.isNaN() || dt > 0.5) { gravity = force; smooth = 0.0; armed = false; inARow = 0 }
            lastMs = atMs
            return 0
        }
        lastMs = atMs
        gravity += (force - gravity) * dt / (GRAVITY_S + dt)
        smooth += (force - gravity - smooth) * dt / (SMOOTH_S + dt)
        if (inARow > 0 && atMs - lastStepMs > MAX_STEP_MS) inARow = 0
        if (smooth < DOWN) armed = true
        if (!armed || smooth < UP || atMs - lastStepMs < MIN_STEP_MS) return 0
        armed = false
        lastStepMs = atMs
        inARow++
        return when {
            inARow < IN_A_ROW -> 0
            inARow == IN_A_ROW -> IN_A_ROW
            else -> 1
        }
    }

    companion object {
        const val IN_A_ROW = 4
        private const val GRAVITY_S = 1.0
        private const val SMOOTH_S = 0.05
        private const val UP = 0.5
        private const val DOWN = -0.35
        private const val MIN_STEP_MS = 300L
        private const val MAX_STEP_MS = 1_300L
    }
}
