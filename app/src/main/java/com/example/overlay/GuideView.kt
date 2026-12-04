package com.example.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.view.MotionEvent
import android.view.View
import com.example.model.DetectedBall
import com.example.model.TableCalibration
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class GuideView(context: Context) : View(context) {

    companion object {
        const val BALL_RADIUS = 55f
        const val HANDLE_TOUCH = 90f
        const val MIN_AIM_LEN = 140f
        const val MAX_AIM_LEN = 1100f
        const val MAX_TRAVEL = 900f
        const val MAX_DEPTH = 4
        const val MAX_BALLS = 8
        const val DEFAULT_FORCE = 0.6f
        const val MIN_FORCE = 0.05f
        const val MAX_FORCE = 1.0f

        private val BALL_COLORS = intArrayOf(
            Color.WHITE,                   // 0 = Cue
            Color.rgb(255, 214, 0),        // 1 = Yellow
            Color.rgb(41, 121, 255),       // 2 = Blue
            Color.rgb(255, 23, 68),        // 3 = Red
            Color.rgb(170, 0, 255),        // 4 = Purple
            Color.rgb(255, 109, 0),        // 5 = Orange
            Color.rgb(0, 230, 118),        // 6 = Green
            Color.rgb(156, 39, 64),        // 7 = Maroon
            Color.rgb(34, 34, 40)          // 8 = Black
        )

        private val DEFAULT_POCKET_X = floatArrayOf(0.13f, 0.50f, 0.86f)
        private val DEFAULT_POCKET_Y = floatArrayOf(0.26f, 0.86f)
    }

    data class Marker(
        val number: Int,
        var x: Float,
        var y: Float,
        var fromDetection: Boolean = false
    )

    private var cueX = 480f
    private var cueY = 540f
    private var aimAngleRad = 0f
    private var aimLen = 420f
    private var force = DEFAULT_FORCE

    private val markers = ArrayList<Marker>()
    private var calibration = TableCalibration(calibrated = false)

    private var touchLocked = true
    private var showLines = true
    private var showAllLines = false

    private var initializedDefaults = false

    // Touch drag tracking
    private enum class DragTarget { NONE, CUE, GHOST, MARKER }

    private var dragTarget = DragTarget.NONE
    private var draggedMarkerIndex = -1
    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L

    // Paints
    private val cueRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 7f
    }

    private val cueDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 34, 227, 212)
        style = Paint.Style.STROKE
        strokeWidth = 6f
        pathEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f)
    }

    private val aimLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val tangentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 245, 183, 49)
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }

    private val thinCuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(95, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val markerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f
    }

    private val markerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 11f
    }

    private val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
    }

    private val stopRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
    }

    private val stopDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 10, 20, 16)
        style = Paint.Style.FILL
    }

    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 30f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val smallLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 24f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!initializedDefaults && w > 0 && h > 0) {
            resetGuides()
            initializedDefaults = true
        }
    }

    fun setTouchLocked(locked: Boolean) {
        touchLocked = locked
        invalidate()
    }

    fun isTouchLocked(): Boolean = touchLocked

    fun toggleLines(): Boolean {
        showLines = !showLines
        invalidate()
        return showLines
    }

    fun isShowingLines(): Boolean = showLines

    fun toggleAllLines(): Boolean {
        showAllLines = !showAllLines
        invalidate()
        return showAllLines
    }

    fun isShowingAllLines(): Boolean = showAllLines

    fun rotateAim(deltaDegrees: Float) {
        aimAngleRad += Math.toRadians(deltaDegrees.toDouble()).toFloat()
        invalidate()
    }

    fun adjustAimLength(deltaPx: Float) {
        aimLen = (aimLen + deltaPx).coerceIn(MIN_AIM_LEN, MAX_AIM_LEN)
        invalidate()
    }

    fun adjustForce(delta: Float): Float {
        force = (force + delta).coerceIn(MIN_FORCE, MAX_FORCE)
        invalidate()
        return force
    }

    fun getForce(): Float = force

    fun addManualBall(): Int {
        if (markers.size >= MAX_BALLS) return markers.size
        val used = markers.map { it.number }.toSet()
        val nextNum = (1..MAX_BALLS).firstOrNull { it !in used } ?: (markers.size + 1)
        val w = max(width, 1080).toFloat()
        val h = max(height, 720).toFloat()
        val offsetIndex = markers.size
        val x = (w * 0.58f + (offsetIndex % 3) * 120f).coerceIn(80f, w - 120f)
        val y = (h * 0.44f + (offsetIndex / 3) * 120f).coerceIn(80f, h - 120f)
        markers.add(Marker(nextNum, x, y, fromDetection = false))
        invalidate()
        return markers.size
    }

    fun removeManualBall(): Int {
        if (markers.isNotEmpty()) {
            markers.removeAt(markers.lastIndex)
            invalidate()
        }
        return markers.size
    }

    fun resetGuides() {
        val w = max(width, 1080).toFloat()
        val h = max(height, 720).toFloat()
        cueX = w * 0.30f
        cueY = h * 0.56f
        aimAngleRad = -0.08f
        aimLen = (w * 0.34f).coerceIn(MIN_AIM_LEN, MAX_AIM_LEN)
        force = DEFAULT_FORCE

        markers.clear()
        markers.add(Marker(1, w * 0.64f, h * 0.50f))
        markers.add(Marker(2, w * 0.72f, h * 0.38f))
        markers.add(Marker(3, w * 0.75f, h * 0.62f))
        invalidate()
    }

    fun setDetectedBalls(balls: List<DetectedBall>) {
        if (balls.isEmpty()) return

        val detectedCue = balls.firstOrNull { it.number == 0 }
        if (detectedCue != null) {
            cueX = detectedCue.x
            cueY = detectedCue.y
        }

        val detectedObjects = balls.filter { it.number in 1..MAX_BALLS }
        if (detectedObjects.isNotEmpty()) {
            // Preserve manual markers whose numbers are not present in this frame
            val byNumber = HashMap<Int, Marker>()
            for (m in markers) {
                if (!m.fromDetection) {
                    byNumber[m.number] = m
                }
            }
            for (d in detectedObjects) {
                byNumber[d.number] = Marker(
                    number = d.number,
                    x = d.x,
                    y = d.y,
                    fromDetection = true
                )
            }
            markers.clear()
            markers.addAll(byNumber.values.sortedBy { it.number }.take(MAX_BALLS))
        }
        invalidate()
    }

    fun setCalibration(cal: TableCalibration) {
        calibration = cal
        invalidate()
    }

    private fun aimAtMarker(target: Marker) {
        val dx = target.x - cueX
        val dy = target.y - cueY
        val dist = hypot(dx, dy)
        if (dist < 1f) return
        aimAngleRad = atan2(dy, dx)
        aimLen = (dist - 2f * BALL_RADIUS).coerceIn(MIN_AIM_LEN, MAX_AIM_LEN)
        invalidate()
    }

    private fun getGhostCenter(): PointF {
        return PointF(
            cueX + cos(aimAngleRad) * aimLen,
            cueY + sin(aimAngleRad) * aimLen
        )
    }

    private fun getPocketCenters(): List<PointF> {
        val w = max(width, 1).toFloat()
        val h = max(height, 1).toFloat()
        val xs = if (calibration.calibrated) {
            floatArrayOf(
                calibration.leftFrac,
                (calibration.leftFrac + calibration.rightFrac) * 0.5f,
                calibration.rightFrac
            )
        } else {
            DEFAULT_POCKET_X
        }
        val ys = if (calibration.calibrated) {
            floatArrayOf(calibration.topFrac, calibration.bottomFrac)
        } else {
            DEFAULT_POCKET_Y
        }

        val pockets = ArrayList<PointF>(6)
        for (yf in ys) {
            for (xf in xs) {
                pockets.add(PointF(xf * w, yf * h))
            }
        }
        return pockets
    }

    private fun ballColor(number: Int): Int {
        return BALL_COLORS[number.coerceIn(0, BALL_COLORS.lastIndex)]
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (touchLocked) return false

        val x = event.x
        val y = event.y

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x
                downY = y
                downTimeMs = System.currentTimeMillis()

                val ghost = getGhostCenter()
                // Prioritize marker tap/drag, ghost handle, cue ball
                var bestMarker = -1
                var bestDist = HANDLE_TOUCH
                for (i in markers.indices) {
                    val d = hypot(x - markers[i].x, y - markers[i].y)
                    if (d < bestDist) {
                        bestDist = d
                        bestMarker = i
                    }
                }
                val ghostDist = hypot(x - ghost.x, y - ghost.y)
                val cueDist = hypot(x - cueX, y - cueY)

                when {
                    bestMarker >= 0 && bestDist <= ghostDist && bestDist <= cueDist -> {
                        dragTarget = DragTarget.MARKER
                        draggedMarkerIndex = bestMarker
                        return true
                    }
                    ghostDist < HANDLE_TOUCH && ghostDist <= cueDist -> {
                        dragTarget = DragTarget.GHOST
                        draggedMarkerIndex = -1
                        return true
                    }
                    cueDist < HANDLE_TOUCH -> {
                        dragTarget = DragTarget.CUE
                        draggedMarkerIndex = -1
                        return true
                    }
                    else -> {
                        dragTarget = DragTarget.NONE
                        draggedMarkerIndex = -1
                        return false
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                when (dragTarget) {
                    DragTarget.CUE -> {
                        cueX = x
                        cueY = y
                        invalidate()
                        return true
                    }
                    DragTarget.GHOST -> {
                        val dx = x - cueX
                        val dy = y - cueY
                        aimAngleRad = atan2(dy, dx)
                        aimLen = hypot(dx, dy).coerceIn(MIN_AIM_LEN, MAX_AIM_LEN)
                        invalidate()
                        return true
                    }
                    DragTarget.MARKER -> {
                        if (draggedMarkerIndex in markers.indices) {
                            val m = markers[draggedMarkerIndex]
                            m.x = x
                            m.y = y
                            m.fromDetection = false
                            invalidate()
                            return true
                        }
                    }
                    DragTarget.NONE -> return false
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val moved = hypot(x - downX, y - downY)
                val elapsed = System.currentTimeMillis() - downTimeMs
                if (event.actionMasked == MotionEvent.ACTION_UP &&
                    dragTarget == DragTarget.MARKER &&
                    draggedMarkerIndex in markers.indices &&
                    moved < 25f &&
                    elapsed < 400L
                ) {
                    aimAtMarker(markers[draggedMarkerIndex])
                }
                dragTarget = DragTarget.NONE
                draggedMarkerIndex = -1
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!showLines) return

        val ghost = getGhostCenter()

        // Optional "Show all lines": pocket -> ball + pocket stop dot + thin cue -> ball
        if (showAllLines) {
            val pockets = getPocketCenters()
            for (m in markers) {
                var nearestPocket: PointF? = null
                var bestD = Float.MAX_VALUE
                for (p in pockets) {
                    val d = hypot(p.x - m.x, p.y - m.y)
                    if (d < bestD) {
                        bestD = d
                        nearestPocket = p
                    }
                }
                if (nearestPocket != null) {
                    val col = ballColor(m.number)
                    pathPaint.color = col
                    pathPaint.alpha = 185
                    canvas.drawLine(m.x, m.y, nearestPocket.x, nearestPocket.y, pathPaint)
                    drawStopDot(canvas, nearestPocket.x, nearestPocket.y, col, m.number.toString())
                }
                canvas.drawLine(cueX, cueY, m.x, m.y, thinCuePaint)
            }
        }

        // Primary shot prediction: cue -> ghost
        canvas.drawLine(cueX, cueY, ghost.x, ghost.y, aimLinePaint)

        // Ghost ball hollow dashed ring
        canvas.drawCircle(ghost.x, ghost.y, BALL_RADIUS, ghostPaint)

        // Nearest marker to ghost is the first ball hit
        val firstHit = markers.minByOrNull { hypot(it.x - ghost.x, it.y - ghost.y) }
        if (firstHit != null) {
            val inDirX = cos(aimAngleRad)
            val inDirY = sin(aimAngleRad)

            var hitDx = firstHit.x - ghost.x
            var hitDy = firstHit.y - ghost.y
            var hitDist = hypot(hitDx, hitDy)
            if (hitDist < 1f) {
                hitDx = inDirX
                hitDy = inDirY
                hitDist = 1f
            }
            val nx = hitDx / hitDist
            val ny = hitDy / hitDist

            val cosCut = (inDirX * nx + inDirY * ny).coerceIn(0.05f, 1f)
            val sinCut = sqrt(max(0f, 1f - cosCut * cosCut))

            // Cue deflection tangent
            var tanX = -ny
            var tanY = nx
            if (tanX * inDirX + tanY * inDirY < 0f) {
                tanX = -tanX
                tanY = -tanY
            }
            val cueTravel = MAX_TRAVEL * force * sinCut
            val cueStopX = ghost.x + tanX * cueTravel
            val cueStopY = ghost.y + tanY * cueTravel
            canvas.drawLine(ghost.x, ghost.y, cueStopX, cueStopY, tangentPaint)
            drawStopDot(canvas, cueStopX, cueStopY, Color.WHITE, "C")

            // Ghost -> target line
            val firstColor = ballColor(firstHit.number)
            pathPaint.color = firstColor
            pathPaint.alpha = 235
            canvas.drawLine(ghost.x, ghost.y, firstHit.x, firstHit.y, pathPaint)

            // Chain collision simulation (max depth 4, each marker struck once)
            val struck = HashSet<Int>()
            simulateChain(
                canvas = canvas,
                ball = firstHit,
                dirX = nx,
                dirY = ny,
                speedFactor = cosCut,
                depth = 0,
                struck = struck
            )
        }

        // Draw cue ball ring + center dot
        canvas.drawCircle(cueX, cueY, BALL_RADIUS, cueRingPaint)
        canvas.drawCircle(cueX, cueY, 8f, cueDotPaint)

        // Draw object ball markers as hollow colored rings + number
        for (m in markers) {
            val col = ballColor(m.number)
            if (m.number == 8) {
                canvas.drawCircle(m.x, m.y, BALL_RADIUS, markerOutlinePaint)
            }
            markerRingPaint.color = col
            canvas.drawCircle(m.x, m.y, BALL_RADIUS, markerRingPaint)

            // Crisp badge near top of ring so real ball center remains visible
            val badgeY = m.y - BALL_RADIUS - 14f
            canvas.drawCircle(m.x, badgeY - 9f, 18f, labelBgPaint)
            labelTextPaint.color = if (m.number == 8) Color.WHITE else col
            canvas.drawText(m.number.toString(), m.x, badgeY, labelTextPaint)
        }
    }

    private fun simulateChain(
        canvas: Canvas,
        ball: Marker,
        dirX: Float,
        dirY: Float,
        speedFactor: Float,
        depth: Int,
        struck: MutableSet<Int>
    ) {
        if (depth >= MAX_DEPTH || speedFactor < 0.04f) return
        if (!struck.add(ball.number)) return

        val travel = MAX_TRAVEL * force * speedFactor
        val ballCol = ballColor(ball.number)

        // Check earliest collision along ray (ball.x, ball.y) + t * (dirX, dirY)
        val collisionDist = 2f * BALL_RADIUS
        var bestT = travel
        var nextHit: Marker? = null

        for (other in markers) {
            if (other.number == ball.number || other.number in struck) continue
            val ox = other.x - ball.x
            val oy = other.y - ball.y
            val proj = ox * dirX + oy * dirY
            if (proj <= 0f || proj > bestT) continue

            val perpSq = ox * ox + oy * oy - proj * proj
            val radSq = collisionDist * collisionDist
            if (perpSq < radSq) {
                val backOff = sqrt(max(0f, radSq - perpSq))
                val impactT = (proj - backOff).coerceAtLeast(0f)
                if (impactT < bestT) {
                    bestT = impactT
                    nextHit = other
                }
            }
        }

        val endX = ball.x + dirX * bestT
        val endY = ball.y + dirY * bestT

        if (ball.number == 8) {
            pathPaint.color = Color.WHITE
            pathPaint.alpha = 180
            canvas.drawLine(ball.x, ball.y, endX, endY, pathPaint)
        }
        pathPaint.color = ballCol
        pathPaint.alpha = 235
        canvas.drawLine(ball.x, ball.y, endX, endY, pathPaint)

        drawStopDot(canvas, endX, endY, ballCol, ball.number.toString())

        if (nextHit != null) {
            val ndx = nextHit.x - endX
            val ndy = nextHit.y - endY
            val nDist = hypot(ndx, ndy)
            if (nDist > 1f) {
                val nx = ndx / nDist
                val ny = ndy / nDist
                val cutCos = (dirX * nx + dirY * ny).coerceIn(0.05f, 1f)
                val nextSpeed = speedFactor * cutCos * 0.88f

                // Draw connection from impact point to struck ball center
                pathPaint.color = ballColor(nextHit.number)
                pathPaint.alpha = 200
                canvas.drawLine(endX, endY, nextHit.x, nextHit.y, pathPaint)

                simulateChain(
                    canvas = canvas,
                    ball = nextHit,
                    dirX = nx,
                    dirY = ny,
                    speedFactor = nextSpeed,
                    depth = depth + 1,
                    struck = struck
                )
            }
        }
    }

    private fun drawStopDot(canvas: Canvas, x: Float, y: Float, color: Int, label: String) {
        val ringCol = if (color == Color.rgb(34, 34, 40)) Color.WHITE else color
        stopRingPaint.color = ringCol
        stopDotPaint.color = ringCol
        canvas.drawCircle(x, y, 16f, stopRingPaint)
        canvas.drawCircle(x, y, 5f, stopDotPaint)

        canvas.drawCircle(x, y - 28f, 13f, labelBgPaint)
        smallLabelPaint.color = ringCol
        canvas.drawText(label, x, y - 20f, smallLabelPaint)
    }
}
