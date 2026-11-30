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
import kotlin.math.hypot
import kotlin.math.min

class CenterButtonsView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onStateChanged: ((start: Boolean, select: Boolean) -> Unit)? = null
    var haptics: HapticsManager? = null

    private var startPressed = false
    private var selectPressed = false

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#111520"); style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#262D40"); style = Paint.Style.STROKE; strokeWidth = 2.5f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 26f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }

    private val startColor = Color.parseColor("#2ECC71")
    private val selectColor = Color.parseColor("#00E5FF")
    private val inactivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1E2434"); style = Paint.Style.FILL
    }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val rect = RectF()
    private var btnRadius = 0f
    private val selectCenter = PointF()
    private val startCenter = PointF()

    private var selectScale = 1.0f
    private var startScale = 1.0f

    class PointF(var x: Float = 0f, var y: Float = 0f)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rect.set(4f, 4f, w - 4f, h - 4f)
        val cy = h / 2f
        btnRadius = min(w, h) * 0.36f
        selectCenter.x = w * 0.30f
        selectCenter.y = cy
        startCenter.x = w * 0.70f
        startCenter.y = cy
        textPaint.textSize = btnRadius * 0.62f
    }

    override fun onDraw(canvas: Canvas) {
        val corner = height / 2f
        canvas.drawRoundRect(rect, corner, corner, basePaint)
        canvas.drawRoundRect(rect, corner, corner, strokePaint)

        drawCenterBtn(canvas, selectCenter, "VIEW", selectPressed, selectColor, selectScale)
        drawCenterBtn(canvas, startCenter, "MENU", startPressed, startColor, startScale)
    }

    private fun drawCenterBtn(
        canvas: Canvas, c: PointF, text: String,
        pressed: Boolean, color: Int, scale: Float
    ) {
        canvas.save()
        canvas.scale(scale, scale, c.x, c.y)

        if (pressed) {
            activePaint.shader = RadialGradient(
                c.x, c.y, btnRadius, color, Color.parseColor("#11161F"), Shader.TileMode.CLAMP
            )
            activePaint.setShadowLayer(16f, 0f, 0f, color)
            canvas.drawCircle(c.x, c.y, btnRadius, activePaint)
            activePaint.clearShadowLayer()
            activePaint.shader = null
            textPaint.color = Color.WHITE
        } else {
            canvas.drawCircle(c.x, c.y, btnRadius, inactivePaint)
            textPaint.color = Color.parseColor("#9BA6C0")
        }

        canvas.drawText(text, c.x, c.y - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint)
        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tag == "editor_mode") return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }

        var newStart = false
        var newSelect = false

        if (event.actionMasked != MotionEvent.ACTION_CANCEL) {
            for (i in 0 until event.pointerCount) {
                if ((event.actionMasked == MotionEvent.ACTION_POINTER_UP || event.actionMasked == MotionEvent.ACTION_UP) &&
                    i == event.actionIndex
                ) {
                    continue
                }
                val px = event.getX(i)
                val py = event.getY(i)
                if (hypot(px - selectCenter.x, py - selectCenter.y) <= btnRadius * 1.6f) newSelect = true
                if (hypot(px - startCenter.x, py - startCenter.y) <= btnRadius * 1.6f) newStart = true
            }
        }

        if (newStart != startPressed) {
            haptics?.vibrate(if (newStart) HapticsManager.Type.RUBBER_PRESS else HapticsManager.Type.RUBBER_RELEASE)
            animateBtn("start", if (newStart) 0.86f else 1.0f)
        }
        if (newSelect != selectPressed) {
            haptics?.vibrate(if (newSelect) HapticsManager.Type.RUBBER_PRESS else HapticsManager.Type.RUBBER_RELEASE)
            animateBtn("select", if (newSelect) 0.86f else 1.0f)
        }

        if (newStart != startPressed || newSelect != selectPressed) {
            startPressed = newStart
            selectPressed = newSelect
            onStateChanged?.invoke(startPressed, selectPressed)
            invalidate()
        }
        return true
    }

    private fun animateBtn(btn: String, to: Float) {
        val from = if (btn == "start") startScale else selectScale
        ValueAnimator.ofFloat(from, to).apply {
            duration = 100
            interpolator = OvershootInterpolator(2.5f)
            addUpdateListener {
                val v = it.animatedValue as Float
                if (btn == "start") startScale = v else selectScale = v
                invalidate()
            }
            start()
        }
    }
}
