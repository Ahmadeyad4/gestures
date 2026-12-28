package com.imaati

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Performs the vertical swipe in other apps. Least privilege: the
 * config declares canPerformGestures only and
 * canRetrieveWindowContent=false, so this service cannot read what
 * is on the screen; it only swipes when the hand gesture fires.
 */
class SwipeAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Nothing to react to; swipes are driven by the camera.
    }

    override fun onInterrupt() {
        // Nothing to interrupt.
    }

    /**
     * One swipe through the middle of the screen, in [direction]:
     * up = next, down = previous, left/right = a horizontal swipe
     * the same way (photos, stories). The horizontal stroke spans
     * the same share of the width as the vertical one does of the
     * height, at the same duration, so paging apps read it as one
     * deliberate page turn rather than a drag.
     */
    fun swipe(direction: Direction): Boolean {
        val metrics = resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        val (startX, startY, endX, endY) = when (direction) {
            Direction.UP -> floatArrayOf(w / 2f, h * 0.72f, w / 2f, h * 0.28f)
            Direction.DOWN -> floatArrayOf(w / 2f, h * 0.28f, w / 2f, h * 0.72f)
            Direction.LEFT -> floatArrayOf(w * 0.78f, h / 2f, w * 0.22f, h / 2f)
            Direction.RIGHT -> floatArrayOf(w * 0.22f, h / 2f, w * 0.78f, h / 2f)
        }
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, SWIPE_DURATION_MS)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    companion object {
        private const val SWIPE_DURATION_MS = 280L

        @Volatile
        var instance: SwipeAccessibilityService? = null
            private set

        /** True when the user has switched this service on in Settings. */
        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val full = "${context.packageName}/${SwipeAccessibilityService::class.java.name}"
            val short = "${context.packageName}/.SwipeAccessibilityService"
            return enabled.split(':').any { it == full || it == short }
        }
    }
}
