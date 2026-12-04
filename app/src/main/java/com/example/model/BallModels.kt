package com.example.model

/**
 * Pure Kotlin representation of a detected billiard ball in screen coordinates.
 */
data class DetectedBall(
    val number: Int, // 0 = cue ball, 1..8 = object balls
    val x: Float,
    val y: Float,
    val confidence: Float = 1f
)

data class TableCalibration(
    val calibrated: Boolean = false,
    val scale: Float = 1f,
    val leftFrac: Float = 0.13f,
    val rightFrac: Float = 0.86f,
    val topFrac: Float = 0.26f,
    val bottomFrac: Float = 0.86f
)
