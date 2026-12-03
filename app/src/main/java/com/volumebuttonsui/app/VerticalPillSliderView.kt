package com.volumebuttonsui.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class PillIcon { SUN, SPEAKER }

/**
 * iOS-style vertical capsule slider. The white fill is clipped to the
 * capsule path and icons are custom-drawn so they always keep contrast
 * against either the white fill or the dark glass track.
 */
class VerticalPillSliderView(context: Context) : View(context) {

    var icon: PillIcon = PillIcon.SUN
        set(value) {
            field = value
            invalidate()
        }

    var muted: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var steps: Int = 100

    var value: Float = 0f
        set(newValue) {
            val clamped = newValue.coerceIn(0f, 1f)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    var onValueChanged: ((Float, Boolean) -> Unit)? = null
    var onDragState: ((Boolean) -> Unit)? = null
    var onStep: (() -> Unit)? = null

    val isDragging: Boolean get() = dragging

    private val density = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackPath = Path()
    private val trackRect = RectF()

    private var dragging = false
    private var lastStep = -1

    private fun dp(value: Float): Float = value * density

    init {
        trackPaint.style = Paint.Style.FILL
        trackPaint.color = Color.parseColor("#66000000")
        fillPaint.style = Paint.Style.FILL
        fillPaint.color = Color.WHITE
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = dp(1f)
        strokePaint.color = Color.parseColor("#1FFFFFFF")
        iconPaint.style = Paint.Style.FILL
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.isFakeBoldText = true
        textPaint.textSize = dp(13f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = minOf(dp(26f), w / 2f)
        trackRect.set(0f, 0f, w, h)
        trackPath.reset()
        trackPath.addRoundRect(trackRect, radius, radius, Path.Direction.CW)

        canvas.drawPath(trackPath, trackPaint)

        val fillTop = h * (1f - value)
        canvas.save()
        canvas.clipPath(trackPath)
        canvas.drawRect(0f, fillTop, w, h, fillPaint)
        canvas.restore()
        canvas.drawPath(trackPath, strokePaint)

        val iconCx = w / 2f
        val iconCy = h - dp(34f)
        val iconSize = dp(22f)
        val iconCovered = iconCy >= fillTop
        val iconColor = if (iconCovered) Color.parseColor("#1C1C1E")
        else Color.parseColor("#E6FFFFFF")

        when (icon) {
            PillIcon.SUN -> drawSun(canvas, iconCx, iconCy, iconSize, iconColor)
            PillIcon.SPEAKER -> {
                val level = when {
                    muted || value <= 0.001f -> 0
                    value < 0.34f -> 1
                    value < 0.67f -> 2
                    else -> 3
                }
                drawSpeaker(canvas, iconCx, iconCy, iconSize, iconColor, level)
            }
        }

        if (dragging) {
            val baseline = dp(27f)
            val textCovered = baseline >= fillTop
            textPaint.color = if (textCovered) Color.parseColor("#1C1C1E")
            else Color.parseColor("#E6FFFFFF")
            val text = "${(value * 100f).roundToInt()}%"
            canvas.drawText(text, w / 2f, baseline, textPaint)
        }
    }

    private fun drawSun(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        iconPaint.style = Paint.Style.FILL
        iconPaint.color = color
        val core = size * 0.24f
        canvas.drawCircle(cx, cy, core, iconPaint)
        iconPaint.style = Paint.Style.STROKE
        iconPaint.strokeWidth = size * 0.09f
        iconPaint.strokeCap = Paint.Cap.ROUND
        val inner = size * 0.36f
        val outer = size * 0.5f
        for (i in 0 until 8) {
            val angle = Math.toRadians(i * 45.0)
            val dx = cos(angle).toFloat()
            val dy = sin(angle).toFloat()
            canvas.drawLine(
                cx + dx * inner, cy + dy * inner,
                cx + dx * outer, cy + dy * outer,
                iconPaint
            )
        }
        iconPaint.style = Paint.Style.FILL
    }

    private fun drawSpeaker(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        size: Float,
        color: Int,
        level: Int
    ) {
        iconPaint.style = Paint.Style.FILL
        iconPaint.color = color
        val body = Path()
        val left = cx - size * 0.42f
        val top = cy - size * 0.16f
        body.moveTo(left, top)
        body.lineTo(cx - size * 0.16f, top)
        body.lineTo(cx + size * 0.08f, cy - size * 0.36f)
        body.lineTo(cx + size * 0.08f, cy + size * 0.36f)
        body.lineTo(cx - size * 0.16f, cy + size * 0.16f)
        body.lineTo(left, cy + size * 0.16f)
        body.close()
        canvas.drawPath(body, iconPaint)

        if (level == 0) {
            iconPaint.style = Paint.Style.STROKE
            iconPaint.strokeWidth = size * 0.09f
            iconPaint.strokeCap = Paint.Cap.ROUND
            val x0 = cx + size * 0.2f
            val x1 = cx + size * 0.44f
            canvas.drawLine(x0, cy - size * 0.2f, x1, cy + size * 0.2f, iconPaint)
            canvas.drawLine(x1, cy - size * 0.2f, x0, cy + size * 0.2f, iconPaint)
            iconPaint.style = Paint.Style.FILL
            return
        }

        iconPaint.style = Paint.Style.STROKE
        iconPaint.strokeWidth = size * 0.085f
        iconPaint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until level) {
            val reach = size * (0.24f + i * 0.16f)
            val wave = Path()
            wave.moveTo(cx + size * 0.16f + reach * 0.4f, cy - reach * 0.7f)
            wave.cubicTo(
                cx + reach, cy - reach * 0.45f,
                cx + reach, cy + reach * 0.45f,
                cx + size * 0.16f + reach * 0.4f, cy + reach * 0.7f
            )
            canvas.drawPath(wave, iconPaint)
        }
        iconPaint.style = Paint.Style.FILL
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                lastStep = (value * steps).roundToInt()
                updateFromY(event.y)
                onDragState?.invoke(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                updateFromY(event.y)
                return true
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                invalidate()
                onDragState?.invoke(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromY(y: Float) {
        val h = height.toFloat().coerceAtLeast(1f)
        val newValue = (1f - y / h).coerceIn(0f, 1f)
        if (newValue != value) {
            value = newValue
            onValueChanged?.invoke(value, true)
            val step = (value * steps).roundToInt()
            if (step != lastStep) {
                lastStep = step
                onStep?.invoke()
            }
        }
    }
}