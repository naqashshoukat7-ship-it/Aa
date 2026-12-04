package com.example.vision

import com.example.model.DetectedBall
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure Kotlin pixel-based billiard ball detector (zero Android framework dependencies).
 * Pipeline:
 * 1. Estimate dominant table felt color in the central playfield.
 * 2. Build an integral image to compute local neighborhood mean around every pixel.
 * 3. Build adaptive local-mean foreground mask + per-color ball masks.
 * 4. Extract 4-connected blobs and apply area, aspect-ratio, and solidity shape filters.
 * 5. Deduplicate overlapping detections and assign cue ball (0) + numbered object balls (1..8).
 */
class BallDetector {

    private data class Candidate(
        val cx: Float,
        val cy: Float,
        val area: Int,
        val circularity: Float,
        val bestColorId: Int,
        val colorScores: IntArray,
        val whiteness: Float
    )

    fun detect(
        pixels: IntArray,
        width: Int,
        height: Int,
        screenWidth: Int,
        screenHeight: Int
    ): List<DetectedBall> {
        if (width < 40 || height < 30 || pixels.size < width * height) {
            return emptyList()
        }

        // Playfield ROI inside screen bounds (excludes top HUD avatars/power bar & extreme edges)
        val roiLeft = (width * 0.08f).toInt().coerceIn(2, width - 4)
        val roiRight = (width * 0.92f).toInt().coerceIn(roiLeft + 10, width - 2)
        val roiTop = (height * 0.16f).toInt().coerceIn(2, height - 4)
        val roiBottom = (height * 0.92f).toInt().coerceIn(roiTop + 10, height - 2)

        // 1. Estimate dominant felt color using coarse grid sampling
        var feltR = 0L
        var feltG = 0L
        var feltB = 0L
        var feltCount = 0
        val step = max(2, min(width, height) / 48)
        for (y in roiTop until roiBottom step step) {
            val rowOff = y * width
            for (x in roiLeft until roiRight step step) {
                val c = pixels[rowOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                // Exclude pure black rails and bright white cue/glare when estimating felt
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                if (maxC in 35..215 && (g >= r - 15 || b >= r - 10) && (maxC - minC) >= 12) {
                    feltR += r
                    feltG += g
                    feltB += b
                    feltCount++
                }
            }
        }
        val avgFeltR = if (feltCount > 0) (feltR / feltCount).toInt() else 18
        val avgFeltG = if (feltCount > 0) (feltG / feltCount).toInt() else 108
        val avgFeltB = if (feltCount > 0) (feltB / feltCount).toInt() else 72

        // 2. Build summed-area tables for R, G, B for fast O(1) adaptive local-mean calculation
        val stride = width + 1
        val sumR = IntArray(stride * (height + 1))
        val sumG = IntArray(stride * (height + 1))
        val sumB = IntArray(stride * (height + 1))

        for (y in 0 until height) {
            val rowOff = y * width
            val curRow = (y + 1) * stride
            val prevRow = y * stride
            var accR = 0
            var accG = 0
            var accB = 0
            for (x in 0 until width) {
                val c = pixels[rowOff + x]
                accR += (c ushr 16) and 0xFF
                accG += (c ushr 8) and 0xFF
                accB += c and 0xFF
                sumR[curRow + x + 1] = sumR[prevRow + x + 1] + accR
                sumG[curRow + x + 1] = sumG[prevRow + x + 1] + accG
                sumB[curRow + x + 1] = sumB[prevRow + x + 1] + accB
            }
        }

        // Expected ball radius in downsampled buffer (~1.8% of width on landscape phone)
        val expectedRadius = max(3.5f, width * 0.019f)
        val winHalf = max(6, (expectedRadius * 2.2f).roundToInt())

        // 3. Adaptive local-mean mask + per-color classification
        val fgMask = BooleanArray(width * height)
        val colorMask = IntArray(width * height) // -1 = none, 0 = cue, 1..8 = object colors

        for (y in roiTop until roiBottom) {
            val y1 = max(0, y - winHalf)
            val y2 = min(height - 1, y + winHalf)
            val rowOff = y * width
            val r1Off = y1 * stride
            val r2Off = (y2 + 1) * stride

            for (x in roiLeft until roiRight) {
                val x1 = max(0, x - winHalf)
                val x2 = min(width - 1, x + winHalf)
                val area = (x2 - x1 + 1) * (y2 - y1 + 1)

                val mr = (sumR[r2Off + x2 + 1] - sumR[r1Off + x2 + 1] - sumR[r2Off + x1] + sumR[r1Off + x1]) / area
                val mg = (sumG[r2Off + x2 + 1] - sumG[r1Off + x2 + 1] - sumG[r2Off + x1] + sumG[r1Off + x1]) / area
                val mb = (sumB[r2Off + x2 + 1] - sumB[r1Off + x2 + 1] - sumB[r2Off + x1] + sumB[r1Off + x1]) / area

                val idx = rowOff + x
                val c = pixels[idx]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF

                val localDiff = abs(r - mr) + abs(g - mg) + abs(b - mb)
                val feltDiff = abs(r - avgFeltR) + abs(g - avgFeltG) + abs(b - avgFeltB)

                if (localDiff > 52 && feltDiff > 58) {
                    val cls = classifyBallPixel(r, g, b)
                    if (cls >= 0) {
                        fgMask[idx] = true
                        colorMask[idx] = cls
                    }
                }
            }
        }

        // 4. Connected components + shape filtering
        val visited = BooleanArray(width * height)
        val queue = IntArray(width * height)
        val minArea = max(10, (Math.PI * expectedRadius * expectedRadius * 0.28).roundToInt())
        val maxArea = max(minArea + 20, (Math.PI * expectedRadius * expectedRadius * 2.9).roundToInt())
        val candidates = ArrayList<Candidate>(24)

        val dx = intArrayOf(1, -1, 0, 0)
        val dy = intArrayOf(0, 0, 1, -1)

        for (y in roiTop until roiBottom) {
            val rowOff = y * width
            for (x in roiLeft until roiRight) {
                val startIdx = rowOff + x
                if (!fgMask[startIdx] || visited[startIdx]) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var sumX = 0L
                var sumY = 0L
                var area = 0
                var minX = x
                var maxX = x
                var minY = y
                var maxY = y
                val colorCounts = IntArray(9)
                var whitePixels = 0

                while (head < tail) {
                    val cur = queue[head++]
                    val cy = cur / width
                    val cx = cur % width
                    area++
                    sumX += cx
                    sumY += cy
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    val cls = colorMask[cur]
                    if (cls in 0..8) {
                        colorCounts[cls]++
                        if (cls == 0) whitePixels++
                    }

                    for (d in 0 until 4) {
                        val nx = cx + dx[d]
                        val ny = cy + dy[d]
                        if (nx in roiLeft until roiRight && ny in roiTop until roiBottom) {
                            val nIdx = ny * width + nx
                            if (fgMask[nIdx] && !visited[nIdx]) {
                                visited[nIdx] = true
                                queue[tail++] = nIdx
                            }
                        }
                    }
                }

                if (area !in minArea..maxArea) continue
                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                val aspect = min(bw, bh).toFloat() / max(bw, bh).toFloat()
                if (aspect < 0.56f) continue

                val fillRatio = area.toFloat() / (bw * bh).toFloat()
                if (fillRatio < 0.38f || fillRatio > 0.94f) continue

                val radiusEst = max(bw, bh) * 0.5f
                if (radiusEst < expectedRadius * 0.52f || radiusEst > expectedRadius * 1.95f) continue

                val whiteness = whitePixels.toFloat() / area.toFloat()
                var bestColor = 1
                var bestScore = -1
                if (whiteness >= 0.62f) {
                    bestColor = 0
                    bestScore = whitePixels
                } else {
                    for (cid in 1..8) {
                        if (colorCounts[cid] > bestScore) {
                            bestScore = colorCounts[cid]
                            bestColor = cid
                        }
                    }
                    // If mostly white stripe + colored band, still treat as object ball if colored pixels exist
                    if (bestScore < max(3, area / 8) && whiteness >= 0.45f) {
                        bestColor = 0
                    }
                }

                val circularity = aspect * (1f - abs(fillRatio - 0.785f))
                candidates.add(
                    Candidate(
                        cx = sumX.toFloat() / area.toFloat(),
                        cy = sumY.toFloat() / area.toFloat(),
                        area = area,
                        circularity = circularity,
                        bestColorId = bestColor,
                        colorScores = colorCounts,
                        whiteness = whiteness
                    )
                )
            }
        }

        if (candidates.isEmpty()) return emptyList()

        // 5. Deduplicate overlapping detections within 1.45 * expectedRadius
        val dedupeDistSq = (expectedRadius * 1.45f) * (expectedRadius * 1.45f)
        val sorted = candidates.sortedByDescending { it.circularity * sqrt(it.area.toFloat()) }
        val deduped = ArrayList<Candidate>(sorted.size)
        for (cand in sorted) {
            var tooClose = false
            for (kept in deduped) {
                val ddx = cand.cx - kept.cx
                val ddy = cand.cy - kept.cy
                if (ddx * ddx + ddy * ddy < dedupeDistSq) {
                    tooClose = true
                    break
                }
            }
            if (!tooClose) deduped.add(cand)
        }

        // 6. Enforce cue ball (max 1) and numbered object balls (1..8, max 8)
        val scaleX = screenWidth.toFloat() / width.toFloat()
        val scaleY = screenHeight.toFloat() / height.toFloat()
        val results = ArrayList<DetectedBall>(9)

        val cueCandidate = deduped
            .filter { it.bestColorId == 0 }
            .maxByOrNull { it.whiteness * it.circularity }

        if (cueCandidate != null) {
            results.add(
                DetectedBall(
                    number = 0,
                    x = cueCandidate.cx * scaleX,
                    y = cueCandidate.cy * scaleY,
                    confidence = cueCandidate.circularity.coerceIn(0.2f, 1f)
                )
            )
        }

        val usedNumbers = BooleanArray(9)
        val objectCandidates = deduped
            .filter { it !== cueCandidate }
            .sortedByDescending { it.area * it.circularity }

        for (cand in objectCandidates) {
            if (results.count { it.number in 1..8 } >= 8) break
            var assigned = if (cand.bestColorId in 1..8 && !usedNumbers[cand.bestColorId]) {
                cand.bestColorId
            } else {
                // Pick next highest-scoring unused color 1..8
                var bestUnused = -1
                var bestScore = -1
                for (cid in 1..8) {
                    if (!usedNumbers[cid] && cand.colorScores[cid] > bestScore) {
                        bestScore = cand.colorScores[cid]
                        bestUnused = cid
                    }
                }
                if (bestUnused == -1) {
                    (1..8).firstOrNull { !usedNumbers[it] } ?: -1
                } else {
                    bestUnused
                }
            }

            if (assigned in 1..8) {
                usedNumbers[assigned] = true
                results.add(
                    DetectedBall(
                        number = assigned,
                        x = cand.cx * scaleX,
                        y = cand.cy * scaleY,
                        confidence = cand.circularity.coerceIn(0.2f, 1f)
                    )
                )
            }
        }

        return results
    }

    private fun classifyBallPixel(r: Int, g: Int, b: Int): Int {
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val sat = maxC - minC

        // 0 = Cue ball (bright white/ivory)
        if (minC > 180 && sat < 52) return 0
        // 8 = Black ball
        if (maxC < 56) return 8
        // 1 = Yellow
        if (r > 165 && g > 135 && b < 105 && r - b > 65) return 1
        // 5 = Orange
        if (r > 175 && g in 70..150 && b < 80 && r - g > 40) return 5
        // 3 = Red
        if (r > 150 && r - g > 55 && r - b > 55) return 3
        // 7 = Maroon
        if (r in 80..155 && g < 65 && b < 65 && r - g > 38) return 7
        // 4 = Purple
        if (r > 90 && b > 105 && g < r - 25 && g < b - 25) return 4
        // 2 = Blue
        if (b > 125 && b - r > 40 && g < b + 15) return 2
        // 6 = Green ball
        if (g > 110 && g - r > 28 && g - b > 22) return 6

        return -1
    }
}
