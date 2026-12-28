package com.imaati

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings tile in the shade: one tap toggles flip mode.
 *
 * Stopping works directly from the tile. Starting is different on
 * Android 14+: a camera-type foreground service cannot be created
 * while the app is in the background (the camera permission is
 * while-in-use, and no background-start exemption covers it), and a
 * tile tap does not put the app in the foreground. So on Android
 * 14+ the tap opens the app, which starts flip mode by itself
 * immediately (EXTRA_AUTOSTART) with no second tap; the user can
 * then leave. On older versions the service starts directly.
 * Missing camera/accessibility permission also opens the app,
 * where the permission section is at the top, instead of failing
 * silently.
 */
class GestureTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { toggle() }
        } else {
            toggle()
        }
    }

    private fun toggle() {
        if (GestureService.isRunning) {
            GestureService.stop(this)
            // The service also requests a tile refresh on destroy;
            // this covers the shade still being open right now.
            updateTile(running = false)
            return
        }
        val cameraGranted =
            checkSelfPermission(Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        if (!cameraGranted || !SwipeAccessibilityService.isEnabled(this)) {
            openApp(autostart = false)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            openApp(autostart = true)
        } else {
            try {
                GestureService.start(this)
                updateTile(running = true)
            } catch (e: Exception) {
                openApp(autostart = true)
            }
        }
    }

    private fun openApp(autostart: Boolean) {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (autostart) putExtra(MainActivity.EXTRA_AUTOSTART, true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pending = PendingIntent.getActivity(
                this,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pending)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun updateTile(running: Boolean = GestureService.isRunning) {
        val tile = qsTile ?: return
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "إيماءاتي"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (running) "التقليب شغال" else "التقليب مطفي"
        }
        tile.updateTile()
    }

    companion object {
        /** Ask the system to refresh the tile after state changes. */
        fun requestUpdate(context: Context) {
            try {
                requestListeningState(
                    context,
                    ComponentName(context, GestureTileService::class.java)
                )
            } catch (e: Exception) {
                // Tile not added yet; nothing to refresh.
            }
        }
    }
}
