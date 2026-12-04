package com.example

import com.example.vision.BallDetector
import com.example.vision.TableCalibrator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BallDetectorAndCalibratorTest {

    @Test
    fun `detects cue ball and colored object balls on green felt`() {
        val w = 360
        val h = 200
        val felt = (0xFF shl 24) or (16 shl 16) or (110 shl 8) or 70
        val pixels = IntArray(w * h) { felt }

        fun drawDisc(cx: Int, cy: Int, r: Int, argb: Int) {
            for (y in (cy - r)..(cy + r)) {
                for (x in (cx - r)..(cx + r)) {
                    if (x in 0 until w && y in 0 until h) {
                        val dx = x - cx
                        val dy = y - cy
                        if (dx * dx + dy * dy <= r * r) {
                            pixels[y * w + x] = argb
                        }
                    }
                }
            }
        }

        // White cue ball at (100, 100)
        drawDisc(100, 100, 7, 0xFFFFFFFF.toInt())
        // Yellow ball at (200, 90)
        drawDisc(200, 90, 7, (0xFF shl 24) or (255 shl 16) or (215 shl 8) or 0)
        // Red ball at (250, 130)
        drawDisc(250, 130, 7, (0xFF shl 24) or (240 shl 16) or (20 shl 8) or 30)

        val detector = BallDetector()
        val detected = detector.detect(pixels, w, h, screenWidth = 1920, screenHeight = 1080)

        assertTrue("Expected at least 3 balls, got ${detected.size}", detected.size >= 3)
        val cue = detected.firstOrNull { it.number == 0 }
        val yellow = detected.firstOrNull { it.number == 1 }
        val red = detected.firstOrNull { it.number == 3 }

        assertTrue("Cue ball should be detected", cue != null)
        assertTrue("Yellow ball (#1) should be detected", yellow != null)
        assertTrue("Red ball (#3) should be detected", red != null)

        assertTrue(abs(cue!!.x - (100f * 1920f / 360f)) < 30f)
        assertTrue(abs(yellow!!.x - (200f * 1920f / 360f)) < 30f)
        assertTrue(abs(red!!.x - (250f * 1920f / 360f)) < 30f)
    }

    @Test
    fun `calibrator finds 3 magenta anchors and rejects missing anchors`() {
        val w = 300
        val h = 180
        val pixels = IntArray(w * h) { 0xFF106E46.toInt() }
        val calibrator = TableCalibrator()

        // Without anchors
        assertFalse(calibrator.calibrate(pixels, w, h).calibrated)

        fun setMagenta2x2(x: Int, y: Int) {
            val magenta = 0xFFFF00FF.toInt()
            pixels[y * w + x] = magenta
            pixels[y * w + x + 1] = magenta
            pixels[(y + 1) * w + x] = magenta
            pixels[(y + 1) * w + x + 1] = magenta
        }

        // Top-left 10%, exact center, bottom-right 70-100%
        setMagenta2x2(18, 12)
        setMagenta2x2(w / 2, h / 2)
        setMagenta2x2(260, 155)

        val cal = calibrator.calibrate(pixels, w, h)
        assertTrue("Calibration should succeed with all 3 magenta anchors", cal.calibrated)
        assertEquals(18f / w, cal.leftFrac, 0.01f)
        assertEquals(260f / w, cal.rightFrac, 0.01f)
        assertEquals(12f / h, cal.topFrac, 0.01f)
        assertEquals(155f / h, cal.bottomFrac, 0.01f)
    }
}
