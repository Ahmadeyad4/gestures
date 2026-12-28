package com.imaati

import kotlin.math.abs
import kotlin.math.hypot

/** The only two gestures this version knows: point up, point down. */
enum class Direction { UP, DOWN }

/**
 * Classifies the 21 MediaPipe hand landmarks (normalised image
 * coordinates, x right, y down) as "index finger pointing clearly up
 * or down, other fingers folded", or null for anything else.
 *
 * Landmark indices: wrist 0, thumb 1-4, index 5-8 (mcp, pip, dip,
 * tip), middle 9-12, ring 13-16, pinky 17-20.
 */
object GestureClassifier {

    fun classify(xs: FloatArray, ys: FloatArray): Direction? {
        if (xs.size < 21 || ys.size < 21) return null

        fun dist(a: Int, b: Int): Float = hypot(xs[a] - xs[b], ys[a] - ys[b])

        // Hand size sanity: ignore a hand that is too far away to read
        // reliably or so close it fills the frame (likely not a
        // deliberate point at the camera).
        val palm = dist(0, 9)
        if (palm < 0.07f || palm > 0.55f) return null

        // Index finger extended: tip clearly farther from the wrist
        // than its pip joint, and the finger itself is long.
        val indexExtended =
            dist(8, 0) > dist(6, 0) * 1.12f && dist(8, 5) > palm * 0.55f
        if (!indexExtended) return null

        // Middle, ring and pinky folded: their tips must not reach
        // meaningfully farther from the wrist than their pip joints.
        // The thumb is ignored; it naturally sticks out when pointing.
        fun folded(tip: Int, pip: Int): Boolean = dist(tip, 0) < dist(pip, 0) * 1.04f
        if (!folded(12, 10) || !folded(16, 14) || !folded(20, 18)) return null

        // Direction from the index knuckle to its tip must be clearly
        // vertical, not diagonal or sideways.
        val dx = xs[8] - xs[5]
        val dy = ys[8] - ys[5]
        if (abs(dy) < 0.07f || abs(dy) < abs(dx) * 1.8f) return null

        return if (dy < 0f) {
            // Tip well above the wrist, so a hand merely raised with a
            // bent finger does not count.
            if (ys[8] < ys[0] - 0.12f) Direction.UP else null
        } else {
            if (ys[8] > ys[0] + 0.08f) Direction.DOWN else null
        }
    }
}

/**
 * One gesture = one flip. The pointing direction must hold for
 * [holdMs] before it fires; after firing, nothing fires again until
 * the gesture disappears for [RESET_MS] (the hand comes down) and
 * the [COOLDOWN_MS] since the flip has passed. Brief frame dropouts
 * while holding do not restart the hold timer.
 */
class GestureGate {

    private var candidate: Direction? = null
    private var candidateSince = 0L
    private var lastSeenAt = 0L
    private var waitingReset = false
    private var noneSince = 0L
    private var lastFiredAt = 0L

    /**
     * Feed one analysed frame. Returns the direction to flip when
     * the gesture completes, otherwise null.
     */
    fun onFrame(direction: Direction?, nowMs: Long, holdMs: Long): Direction? {
        if (waitingReset) {
            if (direction == null) {
                if (noneSince == 0L) noneSince = nowMs
                if (nowMs - noneSince >= RESET_MS &&
                    nowMs - lastFiredAt >= COOLDOWN_MS
                ) {
                    waitingReset = false
                    candidate = null
                    noneSince = 0L
                }
            } else {
                noneSince = 0L
            }
            return null
        }

        if (direction == null) {
            if (candidate != null && nowMs - lastSeenAt > GAP_MS) {
                candidate = null
            }
            return null
        }

        lastSeenAt = nowMs
        if (candidate != direction) {
            candidate = direction
            candidateSince = nowMs
            return null
        }
        if (nowMs - candidateSince >= holdMs &&
            nowMs - lastFiredAt >= COOLDOWN_MS
        ) {
            lastFiredAt = nowMs
            waitingReset = true
            noneSince = 0L
            candidate = null
            return direction
        }
        return null
    }

    fun reset() {
        candidate = null
        waitingReset = false
        noneSince = 0L
    }

    companion object {
        /** Gesture must be gone this long before the next flip arms. */
        const val RESET_MS = 400L

        /** Minimum time between two flips, whatever the hand does. */
        const val COOLDOWN_MS = 900L

        /** Dropout tolerated while holding a gesture. */
        const val GAP_MS = 200L
    }
}
