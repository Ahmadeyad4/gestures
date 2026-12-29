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
    // v3 key: the v2 key's saved value (the fist-flick default the
    // owner tried and found messy) must not cover the new pointing
    // default on existing installs, so the mode starts fresh from
    // this key. Choosing a mode in settings writes here and sticks.
    private const val KEY_GESTURE_MODE = "gesture_mode_v3"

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

    /**
     * How a flip is gestured: a fist flicking open, moving the whole
     * open palm, pointing with the index finger, or a fist with the
     * thumb extended in a direction.
     */
    enum class GestureMode { FLICK, PALM, POINT, THUMB }

    /**
     * Default is pointing with the index finger (the owner tried the
     * fist flick and found it messy, so pointing is the adopted
     * way); the flick and palm-move stay as alternatives.
     */
    fun gestureMode(context: Context): GestureMode =
        when (prefs(context).getString(KEY_GESTURE_MODE, null)) {
            "flick" -> GestureMode.FLICK
            "palm" -> GestureMode.PALM
            "thumb" -> GestureMode.THUMB
            else -> GestureMode.POINT
        }

    fun setGestureMode(context: Context, mode: GestureMode) {
        prefs(context).edit()
            .putString(
                KEY_GESTURE_MODE,
                when (mode) {
                    GestureMode.POINT -> "point"
                    GestureMode.PALM -> "palm"
                    GestureMode.FLICK -> "flick"
                    GestureMode.THUMB -> "thumb"
                }
            )
            .apply()
    }
}
