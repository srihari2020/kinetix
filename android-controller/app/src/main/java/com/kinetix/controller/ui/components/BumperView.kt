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

class BumperView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onStateChanged: ((pressed: Boolean) -> Unit)? = null
    var haptics: HapticsManager? = null

    private var isPressed = false
    private var activePointerId = -1
    private var groupScale = 1.0f

    var label = "LB"

    private val activeColorStart = Color.parseColor("#00E5FF")
    private val activeColorEnd = Color.parseColor("#0082A8")

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A3245"); style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6EAF2"); textSize = 36f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }

    private val rect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rect.set(4f, 4f, w - 4f, h - 4f)
        textPaint.textSize = h * 0.42f
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(groupScale, groupScale, width / 2f, height / 2f)

        val corner = height * 0.35f
        basePaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(),
            Color.parseColor("#1B202E"), Color.parseColor("#111520"), Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, corner, corner, basePaint)
        basePaint.shader = null

        if (isPressed) {
            activePaint.shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                activeColorStart, activeColorEnd, Shader.TileMode.CLAMP
            )
            activePaint.setShadowLayer(20f, 0f, 0f, activeColorStart)
            canvas.drawRoundRect(rect, corner, corner, activePaint)
            activePaint.clearShadowLayer()
            activePaint.shader = null
            strokePaint.color = activeColorStart
            textPaint.color = Color.WHITE
        } else {
            strokePaint.color = Color.parseColor("#2A3245")
            textPaint.color = Color.parseColor("#D0D7E5")
        }

        canvas.drawRoundRect(rect, corner, corner, strokePaint)
        canvas.drawText(label, width / 2f, height / 2f - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint)
        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tag == "editor_mode") return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                activePointerId = event.getPointerId(0)
                setPressedState(true)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (activePointerId == -1) {
                    activePointerId = event.getPointerId(event.actionIndex)
                    setPressedState(true)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (event.getPointerId(event.actionIndex) == activePointerId) {
                    activePointerId = -1
                    setPressedState(false)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activePointerId = -1
                setPressedState(false)
            }
        }
        return true
    }

    private fun setPressedState(pressed: Boolean) {
        if (isPressed == pressed) return
        isPressed = pressed
        haptics?.vibrate(if (pressed) HapticsManager.Type.RUBBER_PRESS else HapticsManager.Type.RUBBER_RELEASE)
        onStateChanged?.invoke(pressed)
        animateScale(if (pressed) 0.91f else 1.0f)
    }

    private fun animateScale(target: Float) {
        ValueAnimator.ofFloat(groupScale, target).apply {
            duration = 95
            interpolator = OvershootInterpolator(2.5f)
            addUpdateListener {
                groupScale = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }
}
