package com.kinetix.controller.v2.ui.components

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import com.kinetix.controller.v2.system.HapticsManager
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Console-grade 8-way circular D-Pad with zero dead-zone gaps,
 * full multi-touch pointer tracking, and micro-haptic feedback.
 *
 * Emits exact lowercase directional strings matching the binary UDP protocol:
 * `"none"`, `"up"`, `"down"`, `"left"`, `"right"`,
 * `"up-left"`, `"up-right"`, `"down-left"`, `"down-right"`.
 */
class DPadGroup @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onDpadChanged: ((String) -> Unit)? = null
    var haptics: HapticsManager? = null

    private var activeDirection: String = "none"
    private var activePointerId: Int = -1

    // Per-direction press scales
    private var upScale = 1.0f
    private var downScale = 1.0f
    private var leftScale = 1.0f
    private var rightScale = 1.0f

    // Console accent colors
    private val upColor = Color.parseColor("#00E5FF")
    private val downColor = Color.parseColor("#FF4081")
    private val leftColor = Color.parseColor("#FF9100")
    private val rightColor = Color.parseColor("#2ECC71")

    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val discStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.parseColor("#2A3142")
    }
    private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f; color = Color.parseColor("#1D2332")
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val centerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val diagDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val separatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f; color = Color.parseColor("#181D2B")
    }

    private var cx = 0f
    private var cy = 0f
    private var discRadius = 0f
    private var arrowSize = 0f

    private val upArrow = Path()
    private val downArrow = Path()
    private val leftArrow = Path()
    private val rightArrow = Path()

    private val upSector = Path()
    private val downSector = Path()
    private val leftSector = Path()
    private val rightSector = Path()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cx = w / 2f
        cy = h / 2f
        discRadius = min(cx, cy) * 0.94f
        arrowSize = discRadius * 0.21f

        val innerR = discRadius * 0.16f
        val outerR = discRadius * 0.95f
        val arrowDist = discRadius * 0.62f

        buildArrow(upArrow, cx, cy - arrowDist, 0f)
        buildArrow(downArrow, cx, cy + arrowDist, 180f)
        buildArrow(leftArrow, cx - arrowDist, cy, -90f)
        buildArrow(rightArrow, cx + arrowDist, cy, 90f)

        buildSector(upSector, cx, cy, innerR, outerR, 225f, 315f)
        buildSector(rightSector, cx, cy, innerR, outerR, 315f, 405f)
        buildSector(downSector, cx, cy, innerR, outerR, 45f, 135f)
        buildSector(leftSector, cx, cy, innerR, outerR, 135f, 225f)
    }

    private fun buildArrow(path: Path, tipX: Float, tipY: Float, rotation: Float) {
        path.reset()
        val s = arrowSize
        path.moveTo(0f, -s * 0.9f)
        path.lineTo(-s * 0.72f, s * 0.42f)
        path.lineTo(s * 0.72f, s * 0.42f)
        path.close()

        val matrix = Matrix()
        matrix.postRotate(rotation)
        matrix.postTranslate(tipX, tipY)
        path.transform(matrix)
    }

    private fun buildSector(
        path: Path, cx: Float, cy: Float, innerR: Float, outerR: Float,
        startAngle: Float, endAngle: Float
    ) {
        path.reset()
        val rect = RectF(cx - outerR, cy - outerR, cx + outerR, cy + outerR)
        val innerRect = RectF(cx - innerR, cy - innerR, cx + innerR, cy + innerR)
        val sweep = endAngle - startAngle
        path.arcTo(rect, startAngle, sweep, true)
        path.arcTo(innerRect, endAngle, -sweep)
        path.close()
    }

    override fun onDraw(canvas: Canvas) {
        // Matte dark radial disc
        discPaint.shader = RadialGradient(
            cx - discRadius * 0.15f, cy - discRadius * 0.15f, discRadius * 1.35f,
            Color.parseColor("#1B202E"), Color.parseColor("#0D1018"), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, discRadius, discPaint)
        discPaint.shader = null
        canvas.drawCircle(cx, cy, discRadius, discStrokePaint)

        // Concentric guide rings
        canvas.drawCircle(cx, cy, discRadius * 0.62f, innerRingPaint)
        canvas.drawCircle(cx, cy, discRadius * 0.18f, innerRingPaint)

        // 8-way subtle sector dividers
        val innerDivider = discRadius * 0.20f
        val outerDivider = discRadius * 0.90f
        for (deg in listOf(22.5, 67.5, 112.5, 157.5, 202.5, 247.5, 292.5, 337.5)) {
            val rad = Math.toRadians(deg)
            canvas.drawLine(
                cx + cos(rad).toFloat() * innerDivider,
                cy + sin(rad).toFloat() * innerDivider,
                cx + cos(rad).toFloat() * outerDivider,
                cy + sin(rad).toFloat() * outerDivider,
                separatorPaint
            )
        }

        val isUp = activeDirection.contains("up")
        val isDown = activeDirection.contains("down")
        val isLeft = activeDirection.contains("left")
        val isRight = activeDirection.contains("right")

        drawDirectionButton(canvas, "up", isUp, upSector, upArrow, upColor, upScale)
        drawDirectionButton(canvas, "down", isDown, downSector, downArrow, downColor, downScale)
        drawDirectionButton(canvas, "left", isLeft, leftSector, leftArrow, leftColor, leftScale)
        drawDirectionButton(canvas, "right", isRight, rightSector, rightArrow, rightColor, rightScale)

        // Subtle diagonal indicators
        drawDiagonalIndicator(canvas, -135.0, activeDirection == "up-left", upColor)
        drawDiagonalIndicator(canvas, -45.0, activeDirection == "up-right", upColor)
        drawDiagonalIndicator(canvas, 135.0, activeDirection == "down-left", downColor)
        drawDiagonalIndicator(canvas, 45.0, activeDirection == "down-right", downColor)

        // Matte center pivot
        centerDotPaint.shader = RadialGradient(
            cx, cy, discRadius * 0.14f,
            Color.parseColor("#2A3142"), Color.parseColor("#131722"), Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, discRadius * 0.12f, centerDotPaint)
        centerDotPaint.shader = null
    }

    private fun drawDiagonalIndicator(canvas: Canvas, deg: Double, active: Boolean, color: Int) {
        val rad = Math.toRadians(deg)
        val r = discRadius * 0.72f
        val px = cx + cos(rad).toFloat() * r
        val py = cy + sin(rad).toFloat() * r
        if (active) {
            diagDotPaint.color = color
            diagDotPaint.setShadowLayer(16f, 0f, 0f, color)
            canvas.drawCircle(px, py, discRadius * 0.055f, diagDotPaint)
            diagDotPaint.clearShadowLayer()
        } else {
            diagDotPaint.color = Color.parseColor("#323A4F")
            canvas.drawCircle(px, py, discRadius * 0.032f, diagDotPaint)
        }
    }

    private fun drawDirectionButton(
        canvas: Canvas, dir: String, isPressed: Boolean,
        sector: Path, arrow: Path, color: Int, scale: Float
    ) {
        canvas.save()
        if (isPressed) {
            val pivotX = when (dir) {
                "left" -> cx - discRadius * 0.5f
                "right" -> cx + discRadius * 0.5f
                else -> cx
            }
            val pivotY = when (dir) {
                "up" -> cy - discRadius * 0.5f
                "down" -> cy + discRadius * 0.5f
                else -> cy
            }
            canvas.scale(scale, scale, pivotX, pivotY)

            glowPaint.color = Color.argb(65, Color.red(color), Color.green(color), Color.blue(color))
            glowPaint.setShadowLayer(24f, 0f, 0f, color)
            canvas.drawPath(sector, glowPaint)
            glowPaint.clearShadowLayer()

            arrowPaint.color = color
            arrowPaint.setShadowLayer(16f, 0f, 0f, color)
        } else {
            arrowPaint.color = Color.parseColor("#5C6682")
            arrowPaint.clearShadowLayer()
        }
        canvas.drawPath(arrow, arrowPaint)
        arrowPaint.clearShadowLayer()
        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tag == "editor_mode") return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = event.getPointerId(0)
                updateFromCoordinates(event.getX(0), event.getY(0))
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                if (activePointerId == -1) {
                    activePointerId = event.getPointerId(idx)
                    updateFromCoordinates(event.getX(idx), event.getY(idx))
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != -1) {
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx >= 0) {
                        updateFromCoordinates(event.getX(idx), event.getY(idx))
                    }
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                if (event.getPointerId(idx) == activePointerId) {
                    activePointerId = -1
                    setDirection("none")
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointerId = -1
                setDirection("none")
                return true
            }
        }
        return true
    }

    private fun updateFromCoordinates(x: Float, y: Float) {
        val dx = x - cx
        val dy = y - cy
        val dist = hypot(dx, dy)

        // Zero dead-zone gaps: tiny 3% center pin only, continuous 8-way 45-degree sectors
        val newDir = if (dist <= discRadius * 0.03f) {
            "none"
        } else {
            val angle = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
            when {
                angle > -22.5 && angle <= 22.5    -> "right"
                angle > 22.5 && angle <= 67.5     -> "down-right"
                angle > 67.5 && angle <= 112.5    -> "down"
                angle > 112.5 && angle <= 157.5   -> "down-left"
                angle > -67.5 && angle <= -22.5   -> "up-right"
                angle > -112.5 && angle <= -67.5  -> "up"
                angle > -157.5 && angle <= -112.5 -> "up-left"
                else                              -> "left"
            }
        }
        setDirection(newDir)
    }

    private fun setDirection(newDir: String) {
        if (newDir == activeDirection) return

        val prev = activeDirection
        activeDirection = newDir

        // Update scales for cardinal components
        for (card in listOf("up", "down", "left", "right")) {
            val wasActive = prev.contains(card)
            val isNowActive = newDir.contains(card)
            if (wasActive != isNowActive) {
                animateDirectionScale(card, if (isNowActive) 0.90f else 1.0f)
            }
        }

        if (newDir != "none") {
            haptics?.vibrate(HapticsManager.Type.DPAD_TICK)
        } else if (prev != "none") {
            haptics?.vibrate(HapticsManager.Type.RUBBER_RELEASE)
        }

        onDpadChanged?.invoke(newDir)
        invalidate()
    }

    private fun animateDirectionScale(dir: String, target: Float) {
        val current = when (dir) {
            "up" -> upScale; "down" -> downScale; "left" -> leftScale; else -> rightScale
        }
        ValueAnimator.ofFloat(current, target).apply {
            duration = 95
            interpolator = OvershootInterpolator(2.5f)
            addUpdateListener {
                val v = it.animatedValue as Float
                when (dir) {
                    "up" -> upScale = v
                    "down" -> downScale = v
                    "left" -> leftScale = v
                    "right" -> rightScale = v
                }
                invalidate()
            }
            start()
        }
    }
}
