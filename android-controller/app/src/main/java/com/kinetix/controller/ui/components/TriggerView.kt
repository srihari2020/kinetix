package com.kinetix.controller.v2.ui.components

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.kinetix.controller.v2.system.HapticsManager

class TriggerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onValueChanged: ((Float) -> Unit)? = null
    var haptics: HapticsManager? = null
    var label: String = "LT"
    var resistanceThreshold = 0.5f

    private var value = 0f
    private var activePointerId = -1
    private var returnAnimator: ValueAnimator? = null

    private val fillColorStart = Color.parseColor("#E94560")
    private val fillColorEnd = Color.parseColor("#9B233C")

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A3245"); style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D0D7E5"); textSize = 32f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }

    private val rect = RectF()
    private val fillRect = RectF()
    private val clipPath = Path()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rect.set(4f, 4f, w - 4f, h - 4f)
        textPaint.textSize = minOf(w, h) * 0.34f
    }

    override fun onDraw(canvas: Canvas) {
        val corner = minOf(width, height) * 0.25f

        basePaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            Color.parseColor("#1B202E"), Color.parseColor("#0F131D"), Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, corner, corner, basePaint)
        basePaint.shader = null

        if (value > 0.01f) {
            val fillTop = rect.bottom - (rect.height() * value)
            fillRect.set(rect.left, fillTop, rect.right, rect.bottom)

            fillPaint.shader = LinearGradient(
                rect.left, fillTop, rect.left, rect.bottom,
                fillColorStart, fillColorEnd, Shader.TileMode.CLAMP
            )
            if (value >= resistanceThreshold) {
                fillPaint.setShadowLayer(18f, 0f, 0f, fillColorStart)
            }
            clipPath.reset()
            clipPath.addRoundRect(rect, corner, corner, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawRect(fillRect, fillPaint)
            canvas.restore()
            fillPaint.clearShadowLayer()
            fillPaint.shader = null
        }

        strokePaint.color = if (value > 0.05f) fillColorStart else Color.parseColor("#2A3245")
        canvas.drawRoundRect(rect, corner, corner, strokePaint)

        textPaint.color = if (value > 0.4f) Color.WHITE else Color.parseColor("#D0D7E5")
        canvas.drawText(label, width / 2f, height / 2f - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tag == "editor_mode") return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                returnAnimator?.cancel()
                activePointerId = event.getPointerId(0)
                updateTrigger(event.getY(0))
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (activePointerId == -1) {
                    returnAnimator?.cancel()
                    val idx = event.actionIndex
                    activePointerId = event.getPointerId(idx)
                    updateTrigger(event.getY(idx))
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx >= 0) updateTrigger(event.getY(idx))
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == activePointerId) {
                    activePointerId = -1
                    haptics?.vibrate(HapticsManager.Type.RUBBER_RELEASE)
                    animateReturn()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointerId = -1
                haptics?.vibrate(HapticsManager.Type.RUBBER_RELEASE)
                animateReturn()
            }
        }
        return true
    }

    private fun updateTrigger(y: Float) {
        // Supports both analog slide up/down AND instant full pull on tap
        val newValue = if (rect.height() > 0f) {
            val slide = 1f - ((y - rect.top) / rect.height()).coerceIn(0f, 1f)
            if (slide < 0.15f) 1.0f else slide.coerceIn(0.2f, 1.0f)
        } else 1.0f

        if (newValue >= resistanceThreshold && value < resistanceThreshold) {
            haptics?.vibrate(HapticsManager.Type.RUBBER_PRESS)
        }
        value = newValue
        onValueChanged?.invoke(value)
        invalidate()
    }

    private fun animateReturn() {
        returnAnimator?.cancel()
        returnAnimator = ValueAnimator.ofFloat(value, 0f).apply {
            duration = 110
            addUpdateListener {
                value = it.animatedValue as Float
                onValueChanged?.invoke(value)
                invalidate()
            }
            start()
        }
    }
}
