package com.imaati

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Owns the MediaPipe HandLandmarker and turns CameraX frames into
 * pointing directions. Shared by the in-app trial mode and the
 * foreground service; only one of them runs at a time, so the camera
 * is never opened twice.
 *
 * Everything is on-device: frames go to the landmarker in memory and
 * are dropped. Nothing is recorded, saved or sent anywhere.
 *
 * [onDirection] is called from MediaPipe's result thread with the
 * classified direction, or null when no pointing hand is visible.
 */
class HandAnalyzer(
    context: Context,
    private val onDirection: (Direction?) -> Unit,
    private val onError: (String) -> Unit
) {

    /** Single thread for CameraX analysis callbacks. */
    val executor: ExecutorService = Executors.newSingleThreadExecutor()

    @Volatile
    private var closed = false
    private var lastFrameAt = 0L
    private var lastTimestamp = 0L
    private var rowBuffer: ByteBuffer? = null

    private val landmarker: HandLandmarker? = try {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET)
            .setDelegate(Delegate.CPU)
            .build()
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(1)
            .setMinHandDetectionConfidence(0.6f)
            .setMinHandPresenceConfidence(0.6f)
            .setMinTrackingConfidence(0.6f)
            .setResultListener { result, _ ->
                if (closed) return@setResultListener
                val hands = result.landmarks()
                val direction = if (hands.isEmpty()) {
                    null
                } else {
                    val points = hands[0]
                    val xs = FloatArray(points.size) { points[it].x() }
                    val ys = FloatArray(points.size) { points[it].y() }
                    GestureClassifier.classify(xs, ys)
                }
                onDirection(direction)
            }
            .setErrorListener { error ->
                if (!closed) onError(error.message ?: "خطأ بالتعرف على اليد")
            }
            .build()
        HandLandmarker.createFromOptions(context.applicationContext, options)
    } catch (e: Exception) {
        onError(e.message ?: "ما كدرت أشغّل التعرف على اليد")
        null
    }

    val isReady: Boolean
        get() = landmarker != null

    /** CameraX analyzer; bind it to an ImageAnalysis use case. */
    fun analyzer(): ImageAnalysis.Analyzer =
        ImageAnalysis.Analyzer { proxy -> analyze(proxy) }

    private fun analyze(proxy: ImageProxy) {
        val lm = landmarker
        val now = SystemClock.uptimeMillis()
        // Light analysis: about 15 frames a second is plenty for a
        // held pointing gesture and keeps battery and heat down.
        if (lm == null || closed || now - lastFrameAt < FRAME_INTERVAL_MS) {
            proxy.close()
            return
        }
        lastFrameAt = now
        try {
            val bitmap = proxy.toUprightBitmap()
            proxy.close()
            // detectAsync needs strictly increasing timestamps.
            var timestamp = SystemClock.uptimeMillis()
            if (timestamp <= lastTimestamp) timestamp = lastTimestamp + 1
            lastTimestamp = timestamp
            lm.detectAsync(BitmapImageBuilder(bitmap).build(), timestamp)
        } catch (e: Exception) {
            try {
                proxy.close()
            } catch (_: Exception) {
                // Already closed.
            }
        }
    }

    /**
     * RGBA_8888 frame to an upright Bitmap. Rows are copied one by
     * one because the plane's row stride may pad past the width, and
     * the sensor rotation is applied so "up" in the image is up in
     * the real world. No mirroring: vertical direction is the same
     * either way, which is all the classifier reads.
     */
    private fun ImageProxy.toUprightBitmap(): Bitmap {
        val plane = planes[0]
        val pixelStride = plane.pixelStride
        val rowBytes = width * pixelStride
        val needed = rowBytes * height
        var dest = rowBuffer
        if (dest == null || dest.capacity() < needed) {
            dest = ByteBuffer.allocate(needed)
            rowBuffer = dest
        }
        dest.clear()
        val src = plane.buffer
        for (y in 0 until height) {
            src.position(y * plane.rowStride)
            src.limit(y * plane.rowStride + rowBytes)
            dest.put(src)
        }
        src.clear()
        dest.rewind()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(dest)
        val rotation = imageInfo.rotationDegrees
        if (rotation == 0) return bitmap
        val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    fun close() {
        closed = true
        try {
            landmarker?.close()
        } catch (_: Exception) {
            // Already closed.
        }
        executor.shutdown()
    }

    companion object {
        const val MODEL_ASSET = "hand_landmarker.task"
        private const val FRAME_INTERVAL_MS = 66L
    }
}
