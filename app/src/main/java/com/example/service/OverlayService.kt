package com.example.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.capture.CaptureStatus
import com.example.overlay.GuideView
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

class OverlayService : Service() {

    companion object {
        const val ACTION_STOP = "com.example.action.OVERLAY_STOP"
        private const val CHANNEL_ID = "aimguide_overlay_channel"
        private const val NOTIF_ID = 2001
        private const val POLL_INTERVAL_MS = 1000L
    }

    private lateinit var windowManager: WindowManager
    private lateinit var guideView: GuideView
    private lateinit var guideParams: WindowManager.LayoutParams

    private lateinit var panelRoot: LinearLayout
    private lateinit var panelParams: WindowManager.LayoutParams
    private lateinit var panelScrollView: ScrollView

    private lateinit var menuChip: TextView
    private lateinit var menuChipParams: WindowManager.LayoutParams

    private lateinit var statusRecordingView: TextView
    private lateinit var statusAutoDetectView: TextView
    private lateinit var statusTableView: TextView
    private lateinit var lockButton: Button
    private lateinit var linesButton: Button
    private lateinit var allLinesButton: Button
    private lateinit var forceLabelView: TextView
    private lateinit var restartCaptureButton: Button

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pollingActive = false
    private var isLocked = true
    private var detectedBallsCount = 0

    private val ballListener = ScreenCaptureService.BallListener { balls ->
        guideView.setDetectedBalls(balls)
        detectedBallsCount = balls.size
        statusAutoDetectView.text = "Auto-detect: ON • $detectedBallsCount balls found"
        updatePanelCaptureStatus()
    }

    private val calibrationListener = ScreenCaptureService.CalibrationListener { cal ->
        guideView.setCalibration(cal)
        if (cal.calibrated) {
            statusTableView.text = String.format(Locale.US, "Table: calibrated ✓ (scale %.2f)", cal.scale)
        } else {
            statusTableView.text = "Table: not calibrated"
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }

        CaptureStatus.overlayActive = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        setupGuideWindow()
        setupPanelWindow()
        setupMenuChipWindow()

        ScreenCaptureService.addBallListener(ballListener)
        ScreenCaptureService.addCalibrationListener(calibrationListener)

        applyLockState(true)
        startStatusPolling()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateScrollViewMaxHeight()
    }

    override fun onDestroy() {
        pollingActive = false
        mainHandler.removeCallbacksAndMessages(null)
        ScreenCaptureService.removeBallListener(ballListener)
        ScreenCaptureService.removeCalibrationListener(calibrationListener)
        CaptureStatus.overlayActive = false

        safeRemoveView(guideView)
        safeRemoveView(panelRoot)
        safeRemoveView(menuChip)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun setupGuideWindow() {
        guideView = GuideView(this)
        guideParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        windowManager.addView(guideView, guideParams)
    }

    private fun setupPanelWindow() {
        val dp = resources.displayMetrics.density
        fun dpPx(v: Int) = (v * dp).roundToInt()

        panelRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpPx(8), dpPx(8), dpPx(8), dpPx(8))
            background = GradientDrawable().apply {
                setColor(Color.argb(222, 10, 26, 20))
                cornerRadius = 12f * dp
                setStroke(dpPx(1), Color.argb(180, 34, 227, 212))
            }
        }

        // Draggable title bar outside ScrollView
        val header = TextView(this).apply {
            text = "AIM GUIDE  ≡"
            setTextColor(Color.rgb(34, 227, 212))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setPadding(dpPx(6), dpPx(4), dpPx(6), dpPx(6))
        }
        panelRoot.addView(header)

        // "Hide menu" stays outside ScrollView, always visible
        val hideMenuBtn = createPanelButton("Hide menu") {
            panelRoot.visibility = View.GONE
            menuChip.visibility = View.VISIBLE
        }
        panelRoot.addView(hideMenuBtn)

        panelScrollView = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
        }
        val scrollContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Status block
        statusRecordingView = createStatusText("Recording: OFF")
        statusAutoDetectView = createStatusText("Auto-detect: OFF (tap Start Overlay in the app)")
        statusTableView = createStatusText("Table: not calibrated")
        forceLabelView = createStatusText("Force: 60%")

        scrollContent.addView(statusRecordingView)
        scrollContent.addView(statusAutoDetectView)
        scrollContent.addView(statusTableView)
        scrollContent.addView(forceLabelView)

        scrollContent.addView(createPanelButton("Rotate −5") { guideView.rotateAim(-5f) })
        scrollContent.addView(createPanelButton("Rotate +5") { guideView.rotateAim(5f) })
        scrollContent.addView(createPanelButton("Line −") { guideView.adjustAimLength(-50f) })
        scrollContent.addView(createPanelButton("Line +") { guideView.adjustAimLength(50f) })
        scrollContent.addView(createPanelButton("Force −") {
            val f = guideView.adjustForce(-0.10f)
            forceLabelView.text = "Force: ${(f * 100).roundToInt()}%"
        })
        scrollContent.addView(createPanelButton("Force +") {
            val f = guideView.adjustForce(0.10f)
            forceLabelView.text = "Force: ${(f * 100).roundToInt()}%"
        })
        scrollContent.addView(createPanelButton("+ Ball") { guideView.addManualBall() })
        scrollContent.addView(createPanelButton("− Ball") { guideView.removeManualBall() })

        lockButton = createPanelButton("Unlock (move guides)") {
            applyLockState(!isLocked)
        }
        scrollContent.addView(lockButton)

        linesButton = createPanelButton("Hide lines") {
            val showing = guideView.toggleLines()
            linesButton.text = if (showing) "Hide lines" else "Show lines"
        }
        scrollContent.addView(linesButton)

        allLinesButton = createPanelButton("Show all lines") {
            val showingAll = guideView.toggleAllLines()
            allLinesButton.text = if (showingAll) "Hide all lines" else "Show all lines"
        }
        scrollContent.addView(allLinesButton)

        scrollContent.addView(createPanelButton("Reset") {
            guideView.resetGuides()
            forceLabelView.text = "Force: ${(guideView.getForce() * 100).roundToInt()}%"
        })

        restartCaptureButton = createPanelButton("Restart capture") {
            openMainForCaptureRestart()
        }
        scrollContent.addView(restartCaptureButton)

        scrollContent.addView(createPanelButton("Start Auto-Detect") {
            openMainForCaptureRestart()
        })

        scrollContent.addView(createPanelButton("Close overlay") {
            stopEverything()
        })

        val legendView = TextView(this).apply {
            text = getString(R.string.legend_panel)
            setTextColor(Color.rgb(180, 220, 205))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setPadding(dpPx(2), dpPx(6), dpPx(2), dpPx(2))
        }
        scrollContent.addView(legendView)

        panelScrollView.addView(scrollContent)
        panelRoot.addView(panelScrollView)

        val metrics = currentDisplayMetrics()
        val panelWidth = dpPx(156)
        panelParams = WindowManager.LayoutParams(
            panelWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (metrics.widthPixels - panelWidth - dpPx(12)).coerceAtLeast(0)
            y = dpPx(24)
        }

        updateScrollViewMaxHeight()
        makeDraggable(header, panelParams, panelRoot, onTap = null)
        windowManager.addView(panelRoot, panelParams)
    }

    private fun setupMenuChipWindow() {
        val dp = resources.displayMetrics.density
        fun dpPx(v: Int) = (v * dp).roundToInt()

        menuChip = TextView(this).apply {
            text = "Menu"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            minWidth = dpPx(56)
            minHeight = dpPx(48)
            setPadding(dpPx(14), dpPx(10), dpPx(14), dpPx(10))
            background = GradientDrawable().apply {
                setColor(Color.argb(195, 13, 45, 34))
                cornerRadius = 24f * dp
                setStroke(dpPx(1), Color.rgb(34, 227, 212))
            }
            visibility = View.GONE
        }

        val metrics = currentDisplayMetrics()
        menuChipParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (metrics.widthPixels - dpPx(88)).coerceAtLeast(0)
            y = dpPx(24)
        }

        makeDraggable(menuChip, menuChipParams, menuChip) {
            menuChip.visibility = View.GONE
            panelRoot.visibility = View.VISIBLE
        }
        windowManager.addView(menuChip, menuChipParams)
    }

    private fun updateScrollViewMaxHeight() {
        val metrics = currentDisplayMetrics()
        val minDim = min(metrics.widthPixels, metrics.heightPixels)
        val maxScrollH = (minDim * 0.75f).toInt().coerceAtLeast(180)
        val lp = panelScrollView.layoutParams as? LinearLayout.LayoutParams
            ?: LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        lp.height = maxScrollH
        panelScrollView.layoutParams = lp
    }

    private fun currentDisplayMetrics(): DisplayMetrics {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return metrics
    }

    private fun createPanelButton(label: String, onClick: () -> Unit): Button {
        val dp = resources.displayMetrics.density
        val padV = (4 * dp).roundToInt()
        val marginV = (2 * dp).roundToInt()
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.WHITE)
            setPadding((6 * dp).roundToInt(), padV, (6 * dp).roundToInt(), padV)
            minHeight = (34 * dp).roundToInt()
            minimumHeight = (34 * dp).roundToInt()
            background = GradientDrawable().apply {
                setColor(Color.argb(235, 24, 58, 44))
                cornerRadius = 7f * dp
                setStroke((1 * dp).roundToInt(), Color.argb(120, 62, 130, 102))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = marginV
                bottomMargin = marginV
            }
            setOnClickListener { onClick() }
        }
    }

    private fun createStatusText(initial: String): TextView {
        val dp = resources.displayMetrics.density
        return TextView(this).apply {
            text = initial
            setTextColor(Color.rgb(210, 240, 228))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setPadding((2 * dp).roundToInt(), (2 * dp).roundToInt(), (2 * dp).roundToInt(), (2 * dp).roundToInt())
        }
    }

    private fun applyLockState(locked: Boolean) {
        isLocked = locked
        if (locked) {
            guideParams.flags = guideParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            lockButton.text = "Unlock (move guides)"
        } else {
            guideParams.flags = guideParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            lockButton.text = "Lock (play game)"
        }
        guideView.setTouchLocked(locked)
        try {
            windowManager.updateViewLayout(guideView, guideParams)
        } catch (_: Throwable) {
        }
    }

    private fun startStatusPolling() {
        pollingActive = true
        scheduleStatusPoll()
    }

    private fun scheduleStatusPoll() {
        if (!pollingActive) return
        mainHandler.postDelayed({
            if (!pollingActive) return@postDelayed
            updatePanelCaptureStatus()
            scheduleStatusPoll()
        }, POLL_INTERVAL_MS)
    }

    private fun updatePanelCaptureStatus() {
        val now = System.currentTimeMillis()
        val lastMs = CaptureStatus.lastFrameMs
        val startedMs = CaptureStatus.startedAtMs
        val state = CaptureStatus.state

        if (state == CaptureStatus.State.ON) {
            val agoSec = if (lastMs > 0L) (now - lastMs) / 1000L else 0L
            val neverFramed = lastMs == 0L && startedMs != 0L && (now - startedMs) > 10_000L
            if (lastMs > 0L && agoSec > 5L) {
                CaptureStatus.markStalled(getString(R.string.err_capture_stalled_frames))
            } else if (neverFramed) {
                CaptureStatus.markStalled(getString(R.string.err_capture_no_frames))
            }
        } else if (state == CaptureStatus.State.STARTING && startedMs != 0L && (now - startedMs) > 10_000L && lastMs == 0L) {
            CaptureStatus.markStalled(getString(R.string.err_capture_no_frames))
        }

        val currentState = CaptureStatus.state
        when (currentState) {
            CaptureStatus.State.ON -> {
                val suffix = if (CaptureStatus.lastFrameMs > 0L) {
                    " • ${(now - CaptureStatus.lastFrameMs) / 1000L}s ago"
                } else ""
                statusRecordingView.text = "Recording: ON • Frames: ${CaptureStatus.frames}$suffix"
                statusRecordingView.setTextColor(Color.rgb(52, 211, 153))
            }
            CaptureStatus.State.STALLED, CaptureStatus.State.ERROR -> {
                val err = CaptureStatus.error ?: getString(R.string.err_projection_failed)
                statusRecordingView.text = "Capture ruk gaya: $err"
                statusRecordingView.setTextColor(Color.rgb(251, 113, 133))
            }
            CaptureStatus.State.STARTING -> {
                statusRecordingView.text = "Recording: STARTING..."
                statusRecordingView.setTextColor(Color.rgb(245, 183, 49))
            }
            CaptureStatus.State.OFF -> {
                statusRecordingView.text = "Recording: OFF"
                statusRecordingView.setTextColor(Color.rgb(210, 240, 228))
                statusAutoDetectView.text = "Auto-detect: OFF (tap Start Overlay in the app)"
            }
        }

        if (CaptureStatus.calibrated) {
            statusTableView.text = String.format(Locale.US, "Table: calibrated ✓ (scale %.2f)", CaptureStatus.calScale)
        } else {
            statusTableView.text = "Table: not calibrated"
        }
    }

    private fun openMainForCaptureRestart() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_RESTART_CAPTURE, true)
        }
        startActivity(intent)
    }

    private fun stopEverything() {
        stopService(Intent(this, ScreenCaptureService::class.java))
        stopSelf()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makeDraggable(
        touchTarget: View,
        params: WindowManager.LayoutParams,
        windowView: View,
        onTap: (() -> Unit)?
    ) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var moved = false

        touchTarget.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).roundToInt()
                    val dy = (event.rawY - touchStartY).roundToInt()
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                    }
                    params.x = startX + dx
                    params.y = startY + dy
                    try {
                        windowManager.updateViewLayout(windowView, params)
                    } catch (_: Throwable) {
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        onTap?.invoke()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun safeRemoveView(view: View?) {
        if (view != null) {
            try {
                windowManager.removeView(view)
            } catch (_: Throwable) {
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_overlay_title),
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
            .setContentTitle(getString(R.string.notif_overlay_title))
            .setContentText(getString(R.string.notif_overlay_text))
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }
}
