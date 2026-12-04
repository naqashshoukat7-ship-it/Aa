package com.example.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.capture.CaptureStatus
import com.example.capture.MediaProjectionHolder
import com.example.model.DetectedBall
import com.example.model.TableCalibration
import com.example.vision.BallDetector
import com.example.vision.TableCalibrator
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.max
import kotlin.math.roundToInt

class ScreenCaptureService : Service() {

    fun interface BallListener {
        fun onBallsDetected(balls: List<DetectedBall>)
    }

    fun interface CalibrationListener {
        fun onCalibrationUpdated(calibration: TableCalibration)
    }

    companion object {
        const val ACTION_START = "com.example.action.CAPTURE_START"
        const val ACTION_STOP = "com.example.action.CAPTURE_STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val CHANNEL_ID = "aimguide_capture_channel"
        private const val NOTIF_ID = 2002
        private const val FRAME_THROTTLE_MS = 500L
        private const val STARTING_WATCHDOG_MS = 8000L
        private const val DOWNSAMPLE_TARGET_WIDTH = 360

        private val ballListeners = CopyOnWriteArraySet<BallListener>()
        private val calibrationListeners = CopyOnWriteArraySet<CalibrationListener>()

        fun addBallListener(listener: BallListener) {
            ballListeners.add(listener)
        }

        fun removeBallListener(listener: BallListener) {
            ballListeners.remove(listener)
        }

        fun addCalibrationListener(listener: CalibrationListener) {
            calibrationListeners.add(listener)
        }

        fun removeCalibrationListener(listener: CalibrationListener) {
            calibrationListeners.remove(listener)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val ballDetector = BallDetector()
    private val tableCalibrator = TableCalibrator()

    private var screenW = 1920
    private var screenH = 1080
    private var screenDensity = 320
    private var captureW = 360
    private var captureH = 202
    private var downsamplePixels: IntArray = IntArray(0)

    @Volatile
    private var lastAnalyzedMs = 0L
    private var rawFrameCounter = 0L

    private val startingWatchdogRunnable = Runnable {
        if (CaptureStatus.state == CaptureStatus.State.STARTING) {
            val msg = getString(R.string.err_capture_starting_timeout)
            CaptureStatus.markStalled(msg)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (t: Throwable) {
            CaptureStatus.markError("${getString(R.string.err_projection_failed)} (${t.javaClass.simpleName})")
            stopSelf()
            return
        }
        CaptureStatus.markStarting()
        mainHandler.removeCallbacks(startingWatchdogRunnable)
        mainHandler.postDelayed(startingWatchdogRunnable, STARTING_WATCHDOG_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            CaptureStatus.markError(getString(R.string.err_service_restarted))
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent.action == ACTION_STOP) {
            stopCaptureInternal(resetState = true)
            stopSelf()
            return START_NOT_STICKY
        }

        if (mediaProjection != null) {
            return START_NOT_STICKY
        }

        try {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            @Suppress("DEPRECATION")
            val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                intent.getParcelableExtra(EXTRA_RESULT_DATA)
            }

            var projection: MediaProjection? = null
            var lastError: Throwable? = null
            if (resultCode == Activity.RESULT_OK && resultData != null) {
                try {
                    projection = mgr.getMediaProjection(resultCode, resultData)
                } catch (t: Throwable) {
                    lastError = t
                }
            }
            if (projection == null) {
                projection = MediaProjectionHolder.take()
            }
            if (projection == null) {
                val baseMsg = getString(R.string.err_projection_failed)
                val fullMsg = if (lastError != null) "$baseMsg (${lastError.javaClass.simpleName})" else baseMsg
                CaptureStatus.markError(fullMsg)
                mainHandler.post {
                    Toast.makeText(applicationContext, fullMsg, Toast.LENGTH_LONG).show()
                }
                stopSelf()
                return START_NOT_STICKY
            }

            mediaProjection = projection
            startPipeline(projection)
        } catch (t: Throwable) {
            val msg = "${getString(R.string.err_projection_failed)} (${t.javaClass.simpleName})"
            CaptureStatus.markError(msg)
            mainHandler.post {
                Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
            }
            stopCaptureInternal(resetState = false)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    private fun startPipeline(projection: MediaProjection) {
        val thread = HandlerThread("aimguide-detector").apply { start() }
        workerThread = thread
        val handler = Handler(thread.looper)
        workerHandler = handler

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        screenW = max(1, metrics.widthPixels)
        screenH = max(1, metrics.heightPixels)
        screenDensity = max(120, metrics.densityDpi)

        val scale = DOWNSAMPLE_TARGET_WIDTH.toFloat() / screenW.toFloat()
        captureW = DOWNSAMPLE_TARGET_WIDTH
        captureH = max(64, (screenH * scale).roundToInt())
        downsamplePixels = IntArray(captureW * captureH)

        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post {
                    stopCaptureInternal(resetState = true)
                    stopSelf()
                }
            }
        }
        projectionCallback = callback
        projection.registerCallback(callback, handler)

        setupVirtualDisplayWithRetry(projection, handler, attempt = 0)
    }

    private fun setupVirtualDisplayWithRetry(
        projection: MediaProjection,
        handler: Handler,
        attempt: Int
    ) {
        try {
            imageReader?.close()
            val reader = ImageReader.newInstance(captureW, captureH, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            reader.setOnImageAvailableListener({ ir ->
                processImage(ir)
            }, handler)

            virtualDisplay?.release()
            virtualDisplay = projection.createVirtualDisplay(
                "AimGuideCapture",
                captureW,
                captureH,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
        } catch (t: Throwable) {
            if (attempt < 2) {
                handler.postDelayed({
                    if (mediaProjection === projection) {
                        setupVirtualDisplayWithRetry(projection, handler, attempt + 1)
                    }
                }, 350L)
            } else {
                val msg = "${getString(R.string.err_projection_failed)} (${t.javaClass.simpleName})"
                CaptureStatus.markError(msg)
                mainHandler.post {
                    Toast.makeText(applicationContext, msg, Toast.LENGTH_LONG).show()
                    stopCaptureInternal(resetState = false)
                    stopSelf()
                }
            }
        }
    }

    private fun processImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return

        try {
            val now = System.currentTimeMillis()
            if (now - lastAnalyzedMs < FRAME_THROTTLE_MS) {
                return
            }
            lastAnalyzedMs = now
            rawFrameCounter++

            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val width = image.width.coerceAtMost(captureW)
            val height = image.height.coerceAtMost(captureH)

            if (downsamplePixels.size < width * height) {
                downsamplePixels = IntArray(width * height)
            }

            for (y in 0 until height) {
                val rowBase = y * rowStride
                val outBase = y * width
                for (x in 0 until width) {
                    val idx = rowBase + x * pixelStride
                    val r = buffer.get(idx).toInt() and 0xFF
                    val g = buffer.get(idx + 1).toInt() and 0xFF
                    val b = buffer.get(idx + 2).toInt() and 0xFF
                    val a = buffer.get(idx + 3).toInt() and 0xFF
                    downsamplePixels[outBase + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }

            // Refresh screen dimensions in case orientation changed between portrait & landscape
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            val curW = max(1, metrics.widthPixels)
            val curH = max(1, metrics.heightPixels)

            val balls = ballDetector.detect(downsamplePixels, width, height, curW, curH)
            CaptureStatus.markFrame(balls.size, now)

            var calibrationUpdate: TableCalibration? = null
            if (rawFrameCounter % 3L == 0L) {
                val cal = tableCalibrator.calibrate(downsamplePixels, width, height)
                CaptureStatus.markCalibration(cal.calibrated, cal.scale)
                calibrationUpdate = cal
            }

            mainHandler.post {
                mainHandler.removeCallbacks(startingWatchdogRunnable)
                for (listener in ballListeners) {
                    listener.onBallsDetected(balls)
                }
                if (calibrationUpdate != null) {
                    for (listener in calibrationListeners) {
                        listener.onCalibrationUpdated(calibrationUpdate)
                    }
                }
            }
        } catch (_: Throwable) {
            // Keep capture alive across occasional transient frame read glitches
        } finally {
            image.close()
        }
    }

    private fun stopCaptureInternal(resetState: Boolean) {
        mainHandler.removeCallbacks(startingWatchdogRunnable)
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        virtualDisplay = null

        try {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Throwable) {
        }
        imageReader = null

        val proj = mediaProjection
        mediaProjection = null
        if (proj != null) {
            try {
                projectionCallback?.let { proj.unregisterCallback(it) }
            } catch (_: Throwable) {
            }
            try {
                proj.stop()
            } catch (_: Throwable) {
            }
        }
        projectionCallback = null

        try {
            workerThread?.quitSafely()
        } catch (_: Throwable) {
        }
        workerThread = null
        workerHandler = null

        if (resetState) {
            CaptureStatus.resetOff()
        }
    }

    override fun onDestroy() {
        stopCaptureInternal(resetState = CaptureStatus.state != CaptureStatus.State.ERROR && CaptureStatus.state != CaptureStatus.State.STALLED)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_capture_title),
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.notif_capture_title))
            .setContentText(getString(R.string.notif_capture_text))
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }
}
