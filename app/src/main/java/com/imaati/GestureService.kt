package com.imaati

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Size
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * Foreground service (camera type) that watches the front camera
 * while the user is in other apps and flips on a pointing gesture.
 * Started only by the user's tap in the app, never at boot, with a
 * visible notification and a stop button in it.
 */
class GestureService : Service(), LifecycleOwner {

    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle
        get() = registry

    private val gate = GestureGate()
    private val palmDetector = PalmSwipeDetector()
    private val flickDetector = FistFlickDetector()
    private var analyzer: HandAnalyzer? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var started = false

    override fun onCreate() {
        super.onCreate()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!started) {
            started = true
            isRunning = true
            startInForeground()
            GestureTileService.requestUpdate(this)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            startCamera()
        }
        // Not sticky: if the system kills it, it stays off until the
        // user starts it again. It never runs on its own.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        GestureTileService.requestUpdate(this)
        started = false
        try {
            cameraProvider?.unbindAll()
        } catch (_: Exception) {
            // Camera already released.
        }
        cameraProvider = null
        analyzer?.close()
        analyzer = null
        gate.reset()
        palmDetector.reset()
        flickDetector.reset()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startCamera() {
        val handAnalyzer = HandAnalyzer(
            context = this,
            onFrame = { frame -> onFrame(frame) },
            onError = { message ->
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        this,
                        "إيماءاتي وقف: $message",
                        Toast.LENGTH_LONG
                    ).show()
                    stopSelf()
                }
            }
        )
        analyzer = handAnalyzer
        if (!handAnalyzer.isReady) {
            // onError already fired during construction.
            return
        }
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            // Stopped while the provider was loading: do not bind.
            if (!started) return@addListener
            try {
                val provider = future.get()
                cameraProvider = provider
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(handAnalyzer.executor, handAnalyzer.analyzer())
                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    analysis
                )
            } catch (e: Exception) {
                Toast.makeText(
                    this,
                    "إيماءاتي ما كدر يفتح الكاميرا الأمامية: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
                stopSelf()
            }
        }, { runnable -> Handler(Looper.getMainLooper()).post(runnable) })
    }

    /** One completed gesture = one swipe in the other app. */
    private fun onFrame(frame: HandFrame) {
        val now = SystemClock.uptimeMillis()
        val fired = when (Prefs.gestureMode(this)) {
            Prefs.GestureMode.FLICK -> flickDetector.onFrame(frame.palm, now)
            Prefs.GestureMode.PALM -> palmDetector.onFrame(frame.palm, now)
            Prefs.GestureMode.POINT ->
                gate.onFrame(frame.pointing, now, Prefs.holdMs(this))
            Prefs.GestureMode.THUMB ->
                gate.onFrame(frame.thumb, now, Prefs.holdMs(this))
        } ?: return
        // Gesture direction = swipe direction (point right, swipe
        // right). The reverse setting flips all four.
        val swipeDirection =
            if (Prefs.reverseDirection(this)) fired.opposite() else fired
        val service = SwipeAccessibilityService.instance
        if (service == null) {
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(
                    this,
                    "إيماءاتي: فعّل خدمة إمكانية الوصول حتى يكدر يقلّب بغير تطبيقات",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }
        if (service.swipe(swipeDirection) && Prefs.vibrateOnFlip(this)) {
            vibrate()
        }
    }

    private fun vibrate() {
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = getSystemService(VibratorManager::class.java)
                manager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vibrator?.vibrate(
                VibrationEffect.createOneShot(60L, VibrationEffect.DEFAULT_AMPLITUDE)
            )
        } catch (_: Exception) {
            // Vibration is only feedback; never crash over it.
        }
    }

    private fun startInForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, GestureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_gesture)
            .setContentTitle("إيماءاتي شغال")
            .setContentText(
                when (Prefs.gestureMode(this)) {
                    Prefs.GestureMode.POINT ->
                        "الكاميرا الأمامية تراقب إيدك: أشر بسبابتك بالاتجاه وثبّتها لحظة. التصوير ما ينحفظ ولا يروح لأي مكان."
                    Prefs.GestureMode.FLICK ->
                        "الكاميرا الأمامية تراقب إيدك: سوِّ قبضة وافتحها بنفضة بالاتجاه اللي تريده، وبعد كل مرة ارجع قبضة. التصوير ما ينحفظ ولا يروح لأي مكان."
                    Prefs.GestureMode.PALM ->
                        "الكاميرا الأمامية تراقب إيدك: حرّك كفك المفتوح بالاتجاه اللي تريده. التصوير ما ينحفظ ولا يروح لأي مكان."
                    Prefs.GestureMode.THUMB ->
                        "الكاميرا الأمامية تراقب إيدك: سوِّ قبضة ومدّ إبهامك بالاتجاه اللي تريده وثبّته لحظة. التصوير ما ينحفظ ولا يروح لأي مكان."
                }
            )
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(
                    R.drawable.ic_stat_gesture,
                    "إيقاف",
                    stopIntent
                ).build()
            )
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "وضع التقليب",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "إشعار ثابت طول ما وضع التقليب بالإشارة شغال"
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "gesture_mode"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.imaati.action.STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val intent = Intent(context, GestureService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GestureService::class.java))
        }
    }
}
