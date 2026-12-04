package com.example.vision

import com.example.model.TableCalibration
import kotlin.math.abs

/**
 * Pure Kotlin magenta anchor calibrator (zero Android dependencies).
 * Scans for 2x2 blocks of pure magenta (#FF00FF) at:
 *  - top-left 10% region
 *  - center (exact center first, then 40-60% region)
 *  - bottom-right 70-100% region
 * Computes table span & scale when all 3 anchors are present and sanity-checked.
 */
class TableCalibrator {

    private data class Point(val x: Int, val y: Int)

    fun calibrate(pixels: IntArray, width: Int, height: Int): TableCalibration {
        if (width < 40 || height < 40 || pixels.size < width * height) {
            return TableCalibration(calibrated = false)
        }

        val tl = findMagentaBlock(
            pixels, width, height,
            xStart = 0,
            xEnd = (width * 0.10f).toInt().coerceAtLeast(2),
            yStart = 0,
            yEnd = (height * 0.10f).toInt().coerceAtLeast(2)
        ) ?: return TableCalibration(calibrated = false)

        // Exact center first, then 40-60% region
        val cx = width / 2
        val cy = height / 2
        val center = findMagentaBlock(
            pixels, width, height,
            xStart = (cx - 4).coerceAtLeast(0),
            xEnd = (cx + 4).coerceAtMost(width - 2),
            yStart = (cy - 4).coerceAtLeast(0),
            yEnd = (cy + 4).coerceAtMost(height - 2)
        ) ?: findMagentaBlock(
            pixels, width, height,
            xStart = (width * 0.40f).toInt(),
            xEnd = (width * 0.60f).toInt().coerceAtMost(width - 2),
            yStart = (height * 0.40f).toInt(),
            yEnd = (height * 0.60f).toInt().coerceAtMost(height - 2)
        ) ?: return TableCalibration(calibrated = false)

        val br = findMagentaBlock(
            pixels, width, height,
            xStart = (width * 0.70f).toInt(),
            xEnd = width - 2,
            yStart = (height * 0.70f).toInt(),
            yEnd = height - 2
        ) ?: return TableCalibration(calibrated = false)

        val spanX = (br.x - tl.x).toFloat()
        val spanY = (br.y - tl.y).toFloat()

        // Sanity-clamped: span > 30% of width and > 20% of height
        if (spanX <= width * 0.30f || spanY <= height * 0.20f) {
            return TableCalibration(calibrated = false)
        }

        // Verify center lies reasonably inside [tl, br]
        if (center.x <= tl.x || center.x >= br.x || center.y <= tl.y || center.y >= br.y) {
            return TableCalibration(calibrated = false)
        }

        val leftFrac = (tl.x.toFloat() / width.toFloat()).coerceIn(0.02f, 0.30f)
        val rightFrac = (br.x.toFloat() / width.toFloat()).coerceIn(0.70f, 0.98f)
        val topFrac = (tl.y.toFloat() / height.toFloat()).coerceIn(0.02f, 0.40f)
        val bottomFrac = (br.y.toFloat() / height.toFloat()).coerceIn(0.65f, 0.98f)

        val normSpanX = rightFrac - leftFrac
        val scale = (normSpanX / 0.73f).coerceIn(0.5f, 1.8f)

        // Ensure center alignment makes sense
        val expectedMidX = (tl.x + br.x) * 0.5f
        if (abs(center.x - expectedMidX) > spanX * 0.25f) {
            return TableCalibration(calibrated = false)
        }

        return TableCalibration(
            calibrated = true,
            scale = scale,
            leftFrac = leftFrac,
            rightFrac = rightFrac,
            topFrac = topFrac,
            bottomFrac = bottomFrac
        )
    }

    private fun findMagentaBlock(
        pixels: IntArray,
        width: Int,
        height: Int,
        xStart: Int,
        xEnd: Int,
        yStart: Int,
        yEnd: Int
    ): Point? {
        val xs = xStart.coerceIn(0, width - 2)
        val xe = xEnd.coerceIn(xs, width - 2)
        val ys = yStart.coerceIn(0, height - 2)
        val ye = yEnd.coerceIn(ys, height - 2)

        for (y in ys..ye) {
            val r0 = y * width
            val r1 = (y + 1) * width
            for (x in xs..xe) {
                if (isMagenta(pixels[r0 + x]) &&
                    isMagenta(pixels[r0 + x + 1]) &&
                    isMagenta(pixels[r1 + x]) &&
                    isMagenta(pixels[r1 + x + 1])
                ) {
                    return Point(x, y)
                }
            }
        }
        return null
    }

    private fun isMagenta(argb: Int): Boolean {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return r >= 245 && g <= 15 && b >= 245
    }
}
