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
     * One vertical swipe through the middle of the screen.
     * [up] = swipe up (next), otherwise swipe down (previous).
     */
    fun swipe(up: Boolean): Boolean {
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels / 2f
        val startY = if (up) metrics.heightPixels * 0.72f else metrics.heightPixels * 0.28f
        val endY = if (up) metrics.heightPixels * 0.28f else metrics.heightPixels * 0.72f
        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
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
