package com.kinetix.controller.v2.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.kinetix.controller.v2.system.HapticsManager
import kotlin.math.*

class JoystickView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onPositionChanged: ((Float, Float) -> Unit)? = null
    var haptics: HapticsManager? = null

    private var centerX = 0f
    private var centerY = 0f
    private var baseRadius = 0f
    private var hatRadius = 0f
    private var hatX = 0f
    private var hatY = 0f
    private var activePointerId = -1
    private val deadZone = 0.06f

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.parseColor("#111520")
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.parseColor("#262D40")
    }
    private val hatPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val hatRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.parseColor("#00E5FF")
    }

    private var isAtEdge = false

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        super.onSizeChanged(w, h, oldW, oldH)
        centerX = w / 2f
        centerY = h / 2f
        baseRadius = min(w, h) / 2f * 0.90f
        hatRadius = baseRadius * 0.42f
        hatX = centerX
        hatY = centerY
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawCircle(centerX, centerY, baseRadius, basePaint)
        canvas.drawCircle(centerX, centerY, baseRadius, strokePaint)

        strokePaint.alpha = 80
        canvas.drawCircle(centerX, centerY, baseRadius * 0.52f, strokePaint)
        strokePaint.alpha = 255

        val isActive = activePointerId != -1
        hatPaint.shader = RadialGradient(
            hatX - hatRadius * 0.25f, hatY - hatRadius * 0.25f, hatRadius * 1.4f,
            if (isActive) Color.parseColor("#2C374F") else Color.parseColor("#22293B"),
            Color.parseColor("#0D1018"),
            Shader.TileMode.CLAMP
        )

        if (isActive) {
            hatRimPaint.setShadowLayer(20f, 0f, 0f, Color.parseColor("#00E5FF"))
            hatRimPaint.color = Color.parseColor("#00E5FF")
        } else {
            hatRimPaint.clearShadowLayer()
            hatRimPaint.color = Color.parseColor("#3B4660")
        }

        canvas.drawCircle(hatX, hatY, hatRadius, hatPaint)
        canvas.drawCircle(hatX, hatY, hatRadius, hatRimPaint)
        hatRimPaint.clearShadowLayer()
        hatPaint.shader = null
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tag == "editor_mode") return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = event.getPointerId(0)
                updateHat(event.getX(0), event.getY(0))
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (activePointerId == -1) {
                    val idx = event.actionIndex
                    activePointerId = event.getPointerId(idx)
                    updateHat(event.getX(idx), event.getY(idx))
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (activePointerId != -1) {
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx >= 0) updateHat(event.getX(idx), event.getY(idx))
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                if (event.getPointerId(idx) == activePointerId) {
                    activePointerId = -1
                    resetHat()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointerId = -1
                resetHat()
                return true
            }
        }
        return true
    }

    private fun updateHat(touchX: Float, touchY: Float) {
        var dx = touchX - centerX
        var dy = touchY - centerY
        val dist = sqrt(dx * dx + dy * dy)
        val maxDist = (baseRadius - hatRadius).coerceAtLeast(1f)

        if (dist > maxDist) {
            dx = dx / dist * maxDist
            dy = dy / dist * maxDist
            if (!isAtEdge) {
                isAtEdge = true
                haptics?.vibrate(HapticsManager.Type.LIGHT_TICK)
            }
        } else {
            isAtEdge = false
        }

        hatX = centerX + dx
        hatY = centerY + dy

        var nx = dx / maxDist
        var ny = -(dy / maxDist)

        if (abs(nx) < deadZone) nx = 0f
        if (abs(ny) < deadZone) ny = 0f

        onPositionChanged?.invoke(nx, ny)
        invalidate()
    }

    private fun resetHat() {
        isAtEdge = false
        hatX = centerX
        hatY = centerY
        onPositionChanged?.invoke(0f, 0f)
        invalidate()
    }
}
