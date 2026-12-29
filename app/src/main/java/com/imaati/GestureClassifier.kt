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
 * Classifies the 21 landmarks as "fist with the thumb extended in
 * one clear direction, the other four fingers folded" — the
 * thumbs-up pose from the owner's photo, rotated to point up,
 * down, right or left — or null for anything else. A diagonal
 * thumb is rejected: one axis must dominate clearly.
 *
 * The thumb is judged on its own chain (mcp 2, ip 3, tip 4): long
 * and straight, with the tip well away from the knuckles, so a
 * fist with the thumb folded across the fingers (tip resting near
 * the ring/pinky knuckles, chain bent) never counts. The index
 * must be folded too, which keeps the pointing pose and an open
 * palm out. Direction is the mcp-to-tip vector.
 */
object ThumbClassifier {

    fun classify(xs: FloatArray, ys: FloatArray): Direction? {
        if (xs.size < 21 || ys.size < 21) return null

        fun dist(a: Int, b: Int): Float = hypot(xs[a] - xs[b], ys[a] - ys[b])

        val palm = dist(0, 9)
        if (palm < 0.07f || palm > 0.55f) return null

        // Index, middle, ring and pinky folded, same test as the
        // pointing classifier but one limit for every direction:
        // a fist held thumb-down or sideways rarely curls as tight
        // as thumb-up, and an extended finger reaches ~1.25x.
        fun folded(tip: Int, pip: Int): Boolean =
            dist(tip, 0) < dist(pip, 0) * 1.12f
        if (!folded(8, 6) || !folded(12, 10) ||
            !folded(16, 14) || !folded(20, 18)
        ) return null

        // Thumb extended: the mcp-to-tip span is long for a thumb
        // and nearly the sum of its two segments (a folded thumb
        // bends at the ip joint and falls well short), and the tip
        // stands clear of the middle knuckle instead of resting
        // across the folded fingers.
        val straightness = dist(4, 2) / (dist(4, 3) + dist(3, 2))
        if (dist(4, 2) < palm * 0.55f || straightness < 0.85f) return null
        if (dist(4, 9) < palm * 0.75f) return null

        val dx = xs[4] - xs[2]
        val dy = ys[4] - ys[2]
        val vertical = abs(dy) >= abs(dx)
        // One axis must dominate clearly, not diagonal. The thumb
        // naturally tilts off-axis more than a pointing index, so
        // both cones accept ~34 degrees; between them nothing fires.
        if (vertical) {
            if (abs(dy) < 0.06f || abs(dy) < abs(dx) * 1.5f) return null
        } else {
            if (abs(dx) < 0.06f || abs(dx) < abs(dy) * 1.5f) return null
        }

        return when {
            vertical && dy < 0f ->
                if (ys[4] < ys[0] - 0.08f) Direction.UP else null
            vertical ->
                if (ys[4] > ys[0] + 0.04f) Direction.DOWN else null
            dx > 0f ->
                // Tip clear past the knuckle row: a thumb merely
                // resting straight across the folded fingers ends
                // at the pinky knuckle and must not read as right.
                if (xs[4] > xs[0] + 0.04f &&
                    xs[4] > maxOf(xs[5], xs[9], xs[13], xs[17]) + 0.03f
                ) Direction.RIGHT else null
            else ->
                if (xs[4] < xs[0] - 0.04f &&
                    xs[4] < minOf(xs[5], xs[9], xs[13], xs[17]) - 0.03f
                ) Direction.LEFT else null
        }
    }
}

/**
 * One gesture = one flip. The pointing direction must hold for
 * [holdMs] before it fires. After firing, that same direction stays
 * blocked until the gesture disappears for [RESET_MS] (the finger
 * folds for a moment, or the hand comes down or opens), so holding
 * the point never repeats; the [COOLDOWN_MS] still guards the next
 * firing itself. Unblocking must not wait for the cooldown: a user
 * who folds and re-points inside it would otherwise stay blocked
 * for as long as they keep pointing. The opposite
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
                if (nowMs - noneSince >= RESET_MS) {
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

/**
 * Palm centre (user-perspective coordinates), whether it is open or
 * a fist, where the fingertips are, and which way the fingers point
 * from the wrist.
 */
class PalmState(
    val centerX: Float,
    val centerY: Float,
    val open: Boolean,
    val fist: Boolean,
    val tipX: Float,
    val tipY: Float,
    val fingerDirX: Float,
    val fingerDirY: Float
)

/**
 * Palm centre from the wrist and knuckles, whether the palm is open
 * (at least three fingers extended) or a fist (at least three
 * fingers folded tight and none extended), the fingertip centroid,
 * and the finger direction (tip centroid minus wrist). Null when no
 * hand of a readable size is there. Coordinates are already mirrored
 * into the user's point of view by HandAnalyzer, so movement right
 * is the user's right.
 */
fun palmState(xs: FloatArray, ys: FloatArray): PalmState? {
    if (xs.size < 21 || ys.size < 21) return null
    fun dist(a: Int, b: Int): Float = hypot(xs[a] - xs[b], ys[a] - ys[b])
    val palm = dist(0, 9)
    if (palm < 0.07f || palm > 0.55f) return null
    val knuckles = intArrayOf(0, 5, 9, 13, 17)
    val cx = knuckles.sumOf { xs[it].toDouble() }.toFloat() / knuckles.size
    val cy = knuckles.sumOf { ys[it].toDouble() }.toFloat() / knuckles.size
    var extended = 0
    var folded = 0
    for ((tip, pip) in listOf(8 to 6, 12 to 10, 16 to 14, 20 to 18)) {
        if (dist(tip, 0) > dist(pip, 0) * 1.12f) extended++
        if (dist(tip, 0) < dist(pip, 0) * 1.04f) folded++
    }
    val tips = intArrayOf(8, 12, 16, 20)
    val tipX = tips.sumOf { xs[it].toDouble() }.toFloat() / tips.size
    val tipY = tips.sumOf { ys[it].toDouble() }.toFloat() / tips.size
    return PalmState(
        cx, cy,
        open = extended >= 3,
        fist = folded >= 3 && extended == 0,
        tipX = tipX,
        tipY = tipY,
        fingerDirX = tipX - xs[0],
        fingerDirY = tipY - ys[0]
    )
}

/**
 * Fist flick: the gesture is a closed fist opening with a flick in
 * a direction — fist opens upward = next, opens downward =
 * previous, and so on right and left. The palm does not stay open
 * and move; opening is the gesture, and the hand must return to a
 * fist before the next one can fire.
 *
 * A stable fist (seen for [FIST_STABLE_MS]) arms the detector and
 * records where the palm centre and fingertips are. If the palm
 * then opens within [OPEN_WINDOW_MS] of the last fist frame, the
 * direction comes from a composite vector: how far the fingertips
 * travelled while opening, plus the palm centre's own movement,
 * plus a share of the direction the extended fingers point from
 * the wrist. One axis must dominate ([RATIO]) and the actual
 * travel (fingertips + centre, without the finger-direction share)
 * must clear [MIN_TRAVEL], so a slow open, an open toward the
 * camera with no clear direction, and a diagonal open never fire.
 * Closing (open to fist) never fires; it only rearms. An open palm
 * moving around never fires either, because only the fist-to-open
 * transition counts.
 */
class FistFlickDetector {

    /** What the detector currently sees, for the trial screen. */
    enum class Seen { NO_HAND, FIST, OPEN, OTHER }

    var seen: Seen = Seen.NO_HAND
        private set

    private var fistSince: Long? = null
    private var lastFistAt = 0L
    private var fistCenterX = 0f
    private var fistCenterY = 0f
    private var fistTipX = 0f
    private var fistTipY = 0f
    private var armed = false
    private var lastFiredAt = Long.MIN_VALUE / 2

    fun onFrame(palm: PalmState?, nowMs: Long): Direction? {
        if (palm == null) {
            seen = Seen.NO_HAND
            fistSince = null
            armed = false
            return null
        }
        if (palm.fist) {
            seen = Seen.FIST
            if (fistSince == null) fistSince = nowMs
            // Baseline tracks the latest fist frame, so a fist that
            // drifts before flicking measures from where it flicked.
            fistCenterX = palm.centerX
            fistCenterY = palm.centerY
            fistTipX = palm.tipX
            fistTipY = palm.tipY
            lastFistAt = nowMs
            if (nowMs - fistSince!! >= FIST_STABLE_MS) armed = true
            return null
        }
        if (!palm.open) {
            // Half-open: the flick is in flight. Keep the arm for a
            // short window; a hand stuck half-open disarms and must
            // make a fist again.
            seen = Seen.OTHER
            fistSince = null
            if (nowMs - lastFistAt > OPEN_WINDOW_MS + HALF_OPEN_GRACE_MS) {
                armed = false
            }
            return null
        }
        seen = Seen.OPEN
        fistSince = null
        if (!armed) return null
        armed = false
        // Slow open: too long between the last fist frame and open.
        if (nowMs - lastFistAt > OPEN_WINDOW_MS) return null
        if (nowMs - lastFiredAt < COOLDOWN_MS) return null

        val tipTravelX = palm.tipX - fistTipX
        val tipTravelY = palm.tipY - fistTipY
        val moveX = palm.centerX - fistCenterX
        val moveY = palm.centerY - fistCenterY
        val travelX = tipTravelX + moveX * MOVE_WEIGHT
        val travelY = tipTravelY + moveY * MOVE_WEIGHT
        // Real travel must be clear on its own; the finger-direction
        // share below only helps pick the axis, it cannot create a
        // gesture out of opening in place toward the camera.
        if (maxOf(abs(travelX), abs(travelY)) < MIN_TRAVEL) return null
        val vx = travelX + palm.fingerDirX * FINGER_DIR_WEIGHT
        val vy = travelY + palm.fingerDirY * FINGER_DIR_WEIGHT
        val direction = when {
            abs(vy) >= abs(vx) * RATIO -> if (vy < 0f) Direction.UP else Direction.DOWN
            abs(vx) >= abs(vy) * RATIO -> if (vx > 0f) Direction.RIGHT else Direction.LEFT
            else -> return null
        }
        lastFiredAt = nowMs
        return direction
    }

    fun reset() {
        seen = Seen.NO_HAND
        fistSince = null
        armed = false
    }

    companion object {
        /** Fist must be held this long before an open can fire. */
        const val FIST_STABLE_MS = 120L

        /** Last fist frame to open must be this fast (a flick). */
        const val OPEN_WINDOW_MS = 500L

        /** Extra time a half-open hand keeps the arm. */
        const val HALF_OPEN_GRACE_MS = 200L

        /** Minimum fingertip/centre travel, as a share of the frame. */
        const val MIN_TRAVEL = 0.05f

        /** Palm-centre movement counts this much beside tip travel. */
        const val MOVE_WEIGHT = 0.7f

        /** Extended-finger direction counts this much. */
        const val FINGER_DIR_WEIGHT = 0.35f

        /** One axis must dominate the other by this much. */
        const val RATIO = 1.5f

        /** Minimum time between two flips (fist re-arm is the main guard). */
        const val COOLDOWN_MS = 450L
    }
}

/**
 * Air-swipe with the whole open palm: the palm centre must travel
 * at least [DIST] of the frame within [WINDOW_MS], clearly along
 * one axis, and the flip fires in the direction of travel. Slow
 * drift never reaches the distance inside the window, and a
 * diagonal travel is rejected.
 *
 * After firing, the detector disarms until the hand stops moving
 * for [STILL_MS] or leaves/closes for [ABSENT_MS] (and the
 * cooldown passes). That is what stops the hand's return stroke —
 * lowering the palm after raising it — from firing the opposite
 * flip: the return is movement, so it never rearms mid-stroke.
 */
class PalmSwipeDetector {

    private data class Sample(val atMs: Long, val x: Float, val y: Float)

    private val history = ArrayDeque<Sample>()
    private var armed = true
    private var lastFiredAt = Long.MIN_VALUE / 2
    private var stillSince: Long? = null
    private var absentSince: Long? = null
    private var lastX = 0f
    private var lastY = 0f
    private var hasLast = false

    fun onFrame(palm: PalmState?, nowMs: Long): Direction? {
        if (palm == null || !palm.open) {
            if (absentSince == null) absentSince = nowMs
            if (nowMs - absentSince!! >= ABSENT_MS) {
                armed = true
                history.clear()
                stillSince = null
            }
            hasLast = false
            return null
        }
        absentSince = null
        val x = palm.centerX
        val y = palm.centerY
        if (hasLast && hypot(x - lastX, y - lastY) < STILL_EPS) {
            if (stillSince == null) stillSince = nowMs
        } else {
            stillSince = null
        }
        lastX = x
        lastY = y
        hasLast = true

        if (!armed) {
            val still = stillSince
            if (still != null && nowMs - still >= STILL_MS &&
                nowMs - lastFiredAt >= COOLDOWN_MS
            ) {
                armed = true
                history.clear()
                history.addLast(Sample(nowMs, x, y))
            }
            return null
        }

        history.addLast(Sample(nowMs, x, y))
        while (history.isNotEmpty() && nowMs - history.first().atMs > WINDOW_MS) {
            history.removeFirst()
        }
        val start = history.first()
        val dx = x - start.x
        val dy = y - start.y
        if (maxOf(abs(dx), abs(dy)) < DIST) return null
        val direction = when {
            abs(dy) >= abs(dx) * RATIO -> if (dy < 0f) Direction.UP else Direction.DOWN
            abs(dx) >= abs(dy) * RATIO -> if (dx > 0f) Direction.RIGHT else Direction.LEFT
            else -> return null
        }
        if (nowMs - lastFiredAt < COOLDOWN_MS) return null
        lastFiredAt = nowMs
        armed = false
        history.clear()
        stillSince = null
        return direction
    }

    fun reset() {
        history.clear()
        armed = true
        stillSince = null
        absentSince = null
        hasLast = false
    }

    companion object {
        /** Travel window: the distance must be covered this fast. */
        const val WINDOW_MS = 700L

        /** Minimum palm-centre travel, as a share of the frame. */
        const val DIST = 0.16f

        /** One axis must dominate the other by this much. */
        const val RATIO = 1.6f

        /** Minimum time between two flips. */
        const val COOLDOWN_MS = 900L

        /** Hand still this long rearms after a flip. */
        const val STILL_MS = 500L

        /** Per-frame movement below this counts as still. */
        const val STILL_EPS = 0.02f

        /** Hand gone or closed this long rearms after a flip. */
        const val ABSENT_MS = 300L
    }
}
