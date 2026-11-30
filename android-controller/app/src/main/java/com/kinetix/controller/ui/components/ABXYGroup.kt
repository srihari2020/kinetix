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

class ABXYGroup @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var state = ActionState()
    var onStateChanged: ((ActionState) -> Unit)? = null
    var haptics: HapticsManager? = null

    data class ActionState(
        var a: Boolean = false,
        var b: Boolean = false,
        var x: Boolean = false,
        var y: Boolean = false
    )

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#111520"); style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#262D40"); style = Paint.Style.STROKE; strokeWidth = 3f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 52f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }

    private val aColor = Color.parseColor("#2ECC71")
    private val bColor = Color.parseColor("#E74C3C")
    private val xColor = Color.parseColor("#3498DB")
    private val yColor = Color.parseColor("#F1C40F")

    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var btnRadius = 0f
    private val aCenter = PointF()
    private val bCenter = PointF()
    private val xCenter = PointF()
    private val yCenter = PointF()

    private var aScale = 1.0f
    private var bScale = 1.0f
    private var xScale = 1.0f
    private var yScale = 1.0f

    class PointF(var x: Float = 0f, var y: Float = 0f)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val cx = w / 2f
        val cy = h / 2f
        val r = (min(w, h) / 2f) * 0.88f
        btnRadius = r * 0.34f

        val offset = r * 0.62f
        aCenter.apply { x = cx; y = cy + offset }
        yCenter.apply { x = cx; y = cy - offset }
        xCenter.apply { x = cx - offset; y = cy }
        bCenter.apply { x = cx + offset; y = cy }
        textPaint.textSize = btnRadius * 0.85f
    }

    override fun onDraw(canvas: Canvas) {
        val ringR = min(width, height) / 2f * 0.94f
        canvas.drawCircle(width / 2f, height / 2f, ringR, basePaint)
        canvas.drawCircle(width / 2f, height / 2f, ringR, strokePaint)

        drawButton(canvas, aCenter, "A", aScale, state.a, aColor)
        drawButton(canvas, bCenter, "B", bScale, state.b, bColor)
        drawButton(canvas, xCenter, "X", xScale, state.x, xColor)
        drawButton(canvas, yCenter, "Y", yScale, state.y, yColor)
    }

    private fun drawButton(
        canvas: Canvas, c: PointF, text: String,
        scale: Float, isPressed: Boolean, accentColor: Int
    ) {
        canvas.save()
        canvas.scale(scale, scale, c.x, c.y)

        btnPaint.shader = RadialGradient(
            c.x - btnRadius * 0.25f, c.y - btnRadius * 0.25f, btnRadius * 1.4f,
            if (isPressed) accentColor else Color.parseColor("#252B3B"),
            if (isPressed) Color.parseColor("#11161F") else Color.parseColor("#141824"),
            Shader.TileMode.CLAMP
        )

        if (isPressed) {
            btnPaint.setShadowLayer(26f, 0f, 0f, accentColor)
        } else {
            btnPaint.clearShadowLayer()
        }

        canvas.drawCircle(c.x, c.y, btnRadius, btnPaint)
        btnPaint.clearShadowLayer()
        btnPaint.shader = null

        strokePaint.color = if (isPressed) accentColor else Color.argb(
            130, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)
        )
        strokePaint.strokeWidth = if (isPressed) 4f else 2.5f
        canvas.drawCircle(c.x, c.y, btnRadius, strokePaint)
        strokePaint.color = Color.parseColor("#262D40")
        strokePaint.strokeWidth = 3f

        textPaint.color = if (isPressed) Color.WHITE else accentColor
        canvas.drawText(text, c.x, c.y - (textPaint.descent() + textPaint.ascent()) / 2f, textPaint)
        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (tag == "editor_mode") return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        updatePointers(event)
        return true
    }

    private fun updatePointers(event: MotionEvent) {
        val oldA = state.a; val oldB = state.b; val oldX = state.x; val oldY = state.y
        var a = false; var b = false; var x = false; var y = false

        val isFinalCancel = event.actionMasked == MotionEvent.ACTION_CANCEL
        if (!isFinalCancel) {
            for (i in 0 until event.pointerCount) {
                if ((event.actionMasked == MotionEvent.ACTION_POINTER_UP || event.actionMasked == MotionEvent.ACTION_UP) &&
                    i == event.actionIndex
                ) {
                    continue
                }
                val px = event.getX(i)
                val py = event.getY(i)
                val hitR = btnRadius * 1.55f

                if (hypot(px - aCenter.x, py - aCenter.y) <= hitR) a = true
                if (hypot(px - bCenter.x, py - bCenter.y) <= hitR) b = true
                if (hypot(px - xCenter.x, py - xCenter.y) <= hitR) x = true
                if (hypot(px - yCenter.x, py - yCenter.y) <= hitR) y = true
            }
        }

        if (a != oldA) {
            state.a = a
            animateScale("a", if (a) 0.86f else 1.0f)
            haptics?.vibrate(if (a) HapticsManager.Type.RUBBER_PRESS else HapticsManager.Type.RUBBER_RELEASE)
        }
        if (b != oldB) {
            state.b = b
            animateScale("b", if (b) 0.86f else 1.0f)
            haptics?.vibrate(if (b) HapticsManager.Type.RUBBER_PRESS else HapticsManager.Type.RUBBER_RELEASE)
        }
        if (x != oldX) {
            state.x = x
            animateScale("x", if (x) 0.86f else 1.0f)
            haptics?.vibrate(if (x) HapticsManager.Type.RUBBER_PRESS else HapticsManager.Type.RUBBER_RELEASE)
        }
        if (y != oldY) {
            state.y = y
            animateScale("y", if (y) 0.86f else 1.0f)
            haptics?.vibrate(if (y) HapticsManager.Type.RUBBER_PRESS else HapticsManager.Type.RUBBER_RELEASE)
        }

        if (a != oldA || b != oldB || x != oldX || y != oldY) {
            onStateChanged?.invoke(state)
            invalidate()
        }
    }

    private fun animateScale(btn: String, to: Float) {
        val from = when (btn) { "a" -> aScale; "b" -> bScale; "x" -> xScale; else -> yScale }
        ValueAnimator.ofFloat(from, to).apply {
            duration = 100
            interpolator = OvershootInterpolator(2.5f)
            addUpdateListener {
                val v = it.animatedValue as Float
                when (btn) { "a" -> aScale = v; "b" -> bScale = v; "x" -> xScale = v; else -> yScale = v }
                invalidate()
            }
            start()
        }
    }
}
