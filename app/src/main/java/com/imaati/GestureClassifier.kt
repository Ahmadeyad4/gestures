package com.imaati

import kotlin.math.abs
import kotlin.math.hypot

/**
 * The four pointing gestures. LEFT/RIGHT are from the user's point
 * of view: HandAnalyzer mirrors the landmark x coordinates (front
 * camera analysis frames are unmirrored, so the user's right hand
 * points toward image-left) before classifying.
 */
enum class Direction {
    UP, DOWN, LEFT, RIGHT;

    fun opposite(): Direction = when (this) {
        UP -> DOWN
        DOWN -> UP
        LEFT -> RIGHT
        RIGHT -> LEFT
    }
}

/**
 * Classifies the 21 MediaPipe hand landmarks (normalised
 * coordinates, x toward the user's right, y down; see [Direction])
 * as "index finger pointing clearly up, down, left or right, other
 * fingers folded", or null for anything else. A diagonal point is
 * rejected: one axis must dominate clearly, so vertical and
 * horizontal never blur into each other.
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

        val dx = xs[8] - xs[5]
        val dy = ys[8] - ys[5]
        val vertical = abs(dy) >= abs(dx)
        val pointingDown = vertical && dy > 0f

        // Index finger extended. Pointing up, the tip is clearly
        // farther from the wrist than its pip joint. That test is
        // biased against pointing down or sideways: the tip travels
        // back toward the wrist, so a fully extended finger can have
        // its tip closer to the wrist than its pip. For those, judge
        // the finger itself instead: long, and straight
        // (knuckle-to-tip nearly the sum of its segments; a bent
        // finger falls well short of that).
        val indexExtended = if (vertical && dy < 0f) {
            dist(8, 0) > dist(6, 0) * 1.12f && dist(8, 5) > palm * 0.55f
        } else {
            val straightness = dist(8, 5) / (dist(8, 6) + dist(6, 5))
            dist(8, 5) > palm * 0.7f && straightness > 0.88f
        }
        if (!indexExtended) return null

        // Middle, ring and pinky folded: their tips must not reach
        // meaningfully farther from the wrist than their pip joints.
        // The thumb is ignored; it naturally sticks out when pointing.
        // Pointing down or sideways, the folded fingers hang and
        // rarely curl as tight, so the limit is a little looser there
        // (1.15 down, 1.10 sideways); an open hand's tips reach
        // ~1.25x or more, so it still fails.
        val foldedLimit = when {
            pointingDown -> 1.15f
            !vertical -> 1.10f
            else -> 1.04f
        }
        fun folded(tip: Int, pip: Int): Boolean =
            dist(tip, 0) < dist(pip, 0) * foldedLimit
        if (!folded(12, 10) || !folded(16, 14) || !folded(20, 18)) return null

        // One axis must dominate clearly, not diagonal. Pointing down
        // the wrist bends and the finger naturally tilts more, so
        // down accepts up to ~35 degrees from vertical (1.4) against
        // up's ~29 (1.8); sideways accepts ~32 degrees from
        // horizontal (1.6). Between those cones nothing fires.
        if (vertical) {
            val verticalRatio = if (pointingDown) 1.4f else 1.8f
            if (abs(dy) < 0.07f || abs(dy) < abs(dx) * verticalRatio) return null
        } else {
            if (abs(dx) < 0.07f || abs(dx) < abs(dy) * 1.6f) return null
        }

        return when {
            vertical && dy < 0f ->
                // Tip well above the wrist, so a hand merely raised
                // with a bent finger does not count.
                if (ys[8] < ys[0] - 0.12f) Direction.UP else null
            vertical ->
                // Tip below the wrist. The margin is smaller than
                // up's: a down point that only just clears the wrist
                // is still deliberate once it has held for holdMs,
                // and the gate's hold is the real guard against a
                // hand merely lowering.
                if (ys[8] > ys[0] + 0.04f) Direction.DOWN else null
            dx > 0f ->
                if (xs[8] > xs[0] + 0.04f) Direction.RIGHT else null
            else ->
                if (xs[8] < xs[0] - 0.04f) Direction.LEFT else null
        }
    }
}

/**
 * One gesture = one flip. The pointing direction must hold for
 * [holdMs] before it fires. After firing, that same direction stays
 * blocked until the gesture disappears for [RESET_MS] (the hand
 * comes down or opens) and the [COOLDOWN_MS] since the flip has
 * passed, so holding the point never repeats. The opposite
 * direction is not blocked: flipping up then immediately pointing
 * down starts its hold at once and fires once hold and cooldown
 * are met, without the hand having to leave the frame first.
 * Brief frame dropouts while holding do not restart the hold timer.
 */
class GestureGate {

    private var candidate: Direction? = null
    private var candidateSince = 0L
    private var lastSeenAt = 0L
    private var blockedDirection: Direction? = null
    private var noneSince = 0L
    private var lastFiredAt = 0L

    /**
     * Feed one analysed frame. Returns the direction to flip when
     * the gesture completes, otherwise null.
     */
    fun onFrame(direction: Direction?, nowMs: Long, holdMs: Long): Direction? {
        if (direction == null) {
            if (blockedDirection != null) {
                if (noneSince == 0L) noneSince = nowMs
                if (nowMs - noneSince >= RESET_MS &&
                    nowMs - lastFiredAt >= COOLDOWN_MS
                ) {
                    blockedDirection = null
                    noneSince = 0L
                }
            }
            if (candidate != null && nowMs - lastSeenAt > GAP_MS) {
                candidate = null
            }
            return null
        }

        noneSince = 0L
        if (direction == blockedDirection) {
            // Still holding the gesture that just fired: no repeat,
            // and it must not keep an opposite candidate alive.
            candidate = null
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
            blockedDirection = direction
            candidate = null
            return direction
        }
        return null
    }

    fun reset() {
        candidate = null
        blockedDirection = null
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
