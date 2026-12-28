package com.imaati

import android.content.Context

/**
 * App settings. Every behaviour has its own independent key, so
 * turning one off never touches the others. Read fresh at the moment
 * a gesture fires, so changes apply without restarting anything.
 */
object Prefs {
    private const val NAME = "imaati_settings"
    private const val KEY_REVERSE = "reverse_direction"
    private const val KEY_HOLD_MS = "hold_ms"
    private const val KEY_VIBRATE = "vibrate_on_flip"
    private const val KEY_AUTO_UPDATE = "auto_update"
    private const val KEY_GESTURE_MODE = "gesture_mode"

    const val HOLD_MIN_MS = 100
    const val HOLD_MAX_MS = 1000
    const val HOLD_STEP_MS = 50
    const val HOLD_DEFAULT_MS = 350

    private fun prefs(context: Context) =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** Point up = swipe down (previous) instead of swipe up (next). */
    fun reverseDirection(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REVERSE, false)

    fun setReverseDirection(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_REVERSE, value).apply()
    }

    /** How long the pointing gesture must hold still before it flips. */
    fun holdMs(context: Context): Long =
        prefs(context).getInt(KEY_HOLD_MS, HOLD_DEFAULT_MS)
            .coerceIn(HOLD_MIN_MS, HOLD_MAX_MS).toLong()

    fun setHoldMs(context: Context, value: Int) {
        prefs(context).edit()
            .putInt(KEY_HOLD_MS, value.coerceIn(HOLD_MIN_MS, HOLD_MAX_MS))
            .apply()
    }

    /** Short buzz when a flip fires. */
    fun vibrateOnFlip(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VIBRATE, true)

    fun setVibrateOnFlip(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_VIBRATE, value).apply()
    }

    /**
     * On opening the app: check for a newer release, download it and
     * open the system installer over the current version. Default on
     * (the owner asked for it). Turning it off stops only the
     * automatic path; the manual update buttons keep working.
     */
    fun autoUpdate(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_UPDATE, true)

    fun setAutoUpdate(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_UPDATE, value).apply()
    }

    /** How a flip is gestured: moving the whole open palm, or pointing. */
    enum class GestureMode { PALM, POINT }

    /**
     * Default is moving the open palm (the owner's chosen way);
     * pointing with the index finger stays as the alternative.
     */
    fun gestureMode(context: Context): GestureMode =
        if (prefs(context).getString(KEY_GESTURE_MODE, null) == "point") {
            GestureMode.POINT
        } else {
            GestureMode.PALM
        }

    fun setGestureMode(context: Context, mode: GestureMode) {
        prefs(context).edit()
            .putString(KEY_GESTURE_MODE, if (mode == GestureMode.POINT) "point" else "palm")
            .apply()
    }
}
