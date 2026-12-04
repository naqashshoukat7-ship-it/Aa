package com.example.capture

import android.media.projection.MediaProjection

/**
 * Single source of truth for live capture & calibration status across services and UI.
 */
object CaptureStatus {
    enum class State {
        OFF,
        STARTING,
        ON,
        STALLED,
        ERROR
    }

    @Volatile var state: State = State.OFF
    @Volatile var frames: Long = 0L
    @Volatile var lastFrameMs: Long = 0L
    @Volatile var startedAtMs: Long = 0L
    @Volatile var error: String? = null
    @Volatile var calibrated: Boolean = false
    @Volatile var calScale: Float = 1.0f
    @Volatile var ballsCount: Int = 0
    @Volatile var overlayActive: Boolean = false

    fun markStarting(nowMs: Long = System.currentTimeMillis()) {
        state = State.STARTING
        frames = 0L
        lastFrameMs = 0L
        startedAtMs = nowMs
        error = null
        ballsCount = 0
    }

    fun markFrame(detectedBalls: Int, nowMs: Long = System.currentTimeMillis()) {
        frames += 1L
        lastFrameMs = nowMs
        ballsCount = detectedBalls
        state = State.ON
        error = null
    }

    fun markCalibration(isCalibrated: Boolean, scale: Float) {
        calibrated = isCalibrated
        calScale = scale
    }

    fun markStalled(message: String) {
        state = State.STALLED
        error = message
    }

    fun markError(message: String) {
        state = State.ERROR
        error = message
    }

    fun resetOff() {
        state = State.OFF
        frames = 0L
        lastFrameMs = 0L
        startedAtMs = 0L
        ballsCount = 0
    }
}

/**
 * Static fallback holder for MediaProjection across service boundaries if needed.
 */
object MediaProjectionHolder {
    @Volatile
    private var projection: MediaProjection? = null

    fun set(mediaProjection: MediaProjection?) {
        projection = mediaProjection
    }

    fun take(): MediaProjection? {
        val current = projection
        projection = null
        return current
    }
}
