package com.volumebuttonsui.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.Gravity
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The permanent floating edge strip. A single lightweight View that is the
 * only overlay resident in memory while the quick panel is closed.
 */
class EdgeHandleView(
    private val service: VolumeEdgeAccessibilityService,
    private val prefs: PrefsManager
) : View(service) {

    interface Callbacks {
        fun onRequestOpenPanel()
        fun onRequestScreenshot()
    }

    var callbacks: Callbacks? = null

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val volume = VolumeHelper(context)
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var toast: QuickVolumeToast? = null

    private var side = prefs.edgeSide
    private var barColor = prefs.colorInt()
    private var opacity = prefs.opacityPct / 100f
    private var visualThickness = dp(prefs.thicknessDp.toFloat())
    private var lengthPx = dp(prefs.lengthDp.toFloat())

    private var paramsRef: WindowManager.LayoutParams? = null

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var moved = false
    private var triggered = false
    private var sliding = false
    private var longPressFired = false
    private var startVolume = 0f
    private var stream = AudioManager.STREAM_MUSIC

    private val longPressRunnable = Runnable {
        if (!moved && !triggered && !longPressFired && prefs.longPressShot) {
            longPressFired = true
            haptic(HapticFeedbackConstants.CONTEXT_CLICK)
            callbacks?.onRequestScreenshot()
        }
    }

    private fun dp(value: Float): Float = value * density

    fun attachLayoutParams(params: WindowManager.LayoutParams) {
        paramsRef = params
        recomputeLayout()
    }

    fun desiredWidthPx(): Int =
        max(dp(16f), visualThickness + dp(10f)).roundToInt()

    fun desiredHeightPx(): Int {
        val userLength = dp(prefs.lengthDp.toFloat())
        val screenHeight = service.screenHeightPx().toFloat()
        val clamped = if (service.isLandscape()) {
            minOf(userLength, screenHeight * 0.45f)
        } else {
            userLength
        }
        return clamped.roundToInt().coerceAtLeast(dp(24f).roundToInt())
    }

    fun buildLayoutParams(): WindowManager.LayoutParams {
        val params = WindowManager.LayoutParams(
            desiredWidthPx(),
            desiredHeightPx(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = (if (side == "right") Gravity.END else Gravity.START) or Gravity.TOP
        params.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        params.x = 0
        params.y = computeYOffset(params.height)
        return params
    }

    private fun computeYOffset(height: Int): Int {
        val available = (service.screenHeightPx() - height).coerceAtLeast(0)
        return (available * (prefs.positionPct / 100f)).roundToInt()
    }

    fun refreshFromPrefs() {
        side = prefs.edgeSide
        barColor = prefs.colorInt()
        opacity = prefs.opacityPct / 100f
        visualThickness = dp(prefs.thicknessDp.toFloat())
        lengthPx = dp(prefs.lengthDp.toFloat())
        recomputeLayout()
        invalidate()
    }

    private fun recomputeLayout() {
        val params = paramsRef ?: return
        val newWidth = desiredWidthPx()
        val newHeight = desiredHeightPx()
        params.width = newWidth
        params.height = newHeight
        params.gravity = (if (side == "right") Gravity.END else Gravity.START) or Gravity.TOP
        params.x = 0
        params.y = computeYOffset(newHeight)
        if (isAttachedToWindow) {
            try {
                wm.updateViewLayout(this, params)
            } catch (_: Exception) {
                // View may be mid-detach.
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(desiredWidthPx(), desiredHeightPx())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val t = visualThickness.coerceAtMost(w)
        val r = dp(4f)
        rect.set(
            if (side == "right") w - t else 0f,
            0f,
            if (side == "right") w else t,
            h
        )
        path.reset()
        // Outer corners stay square and flush against the bezel; inner
        // corners are softly rounded.
        val radii = if (side == "right") {
            floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        } else {
            floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        }
        path.addRoundRect(rect, radii, Path.Direction.CW)
        paint.style = Paint.Style.FILL
        paint.color = barColor
        paint.alpha = (opacity.coerceIn(0f, 1f) * 255f).roundToInt()
        canvas.drawPath(path, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                downTime = System.currentTimeMillis()
                moved = false
                triggered = false
                sliding = false
                longPressFired = false
                parent?.requestDisallowInterceptTouchEvent(true)
                if (prefs.longPressShot) {
                    handler.postDelayed(longPressRunnable, 420L)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                val inward = if (side == "right") -dx else dx
                if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    moved = true
                    handler.removeCallbacks(longPressRunnable)
                }

                if (!triggered &&
                    inward > dp(22f) &&
                    abs(dx) > abs(dy) * 1.2f
                ) {
                    triggered = true
                    handler.removeCallbacks(longPressRunnable)
                    haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                    callbacks?.onRequestOpenPanel()
                    return true
                }

                if (!triggered && prefs.slideVolume &&
                    abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.2f
                ) {
                    if (!sliding) {
                        sliding = true
                        stream = volume.activeStream()
                        startVolume = volume.read(stream)
                        volume.resetStepCache()
                        handler.removeCallbacks(longPressRunnable)
                    }
                    val travel = lengthPx.coerceAtLeast(dp(48f))
                    val target = (startVolume - dy / travel).coerceIn(0f, 1f)
                    val changed = volume.writeFromFloat(stream, target)
                    if (changed && prefs.haptic) {
                        haptic(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    showToast(target)
                    return true
                }
            }

            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                if (sliding) {
                    sliding = false
                    volume.resetStepCache()
                    scheduleToastHide()
                } else if (!moved && !longPressFired && !triggered && prefs.tapOpen) {
                    haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                    callbacks?.onRequestOpenPanel()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                if (sliding) {
                    sliding = false
                    volume.resetStepCache()
                    scheduleToastHide()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun haptic(constant: Int) {
        if (prefs.haptic) performHapticFeedback(constant)
    }

    private fun showToast(fraction: Float) {
        val t = toast ?: QuickVolumeToast(service, side).also { toast = it }
        t.show(fraction, paramsRef)
    }

    private fun scheduleToastHide() {
        handler.postDelayed({ toast?.hide() }, 800L)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacksAndMessages(null)
        toast?.hide()
        toast = null
        super.onDetachedFromWindow()
    }

    /** Tiny transient pill showing the live quick-volume percentage. */
    private class QuickVolumeToast(
        private val context: Context,
        private val side: String
    ) {
        private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        private val view = ToastView(context)
        private var attached = false
        private val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )

        fun show(fraction: Float, edgeParams: WindowManager.LayoutParams?) {
            view.setPercent((fraction * 100f).roundToInt().coerceIn(0, 100))
            params.gravity = (if (side == "right") Gravity.END else Gravity.START) or Gravity.TOP
            val density = context.resources.displayMetrics.density
            params.x = ((edgeParams?.width ?: (16 * density).toInt()) + (8 * density).toInt())
            val edgeHeight = edgeParams?.height ?: (135 * density).toInt()
            val edgeY = edgeParams?.y ?: 0
            params.y = edgeY + edgeHeight / 2 - (28 * density).toInt()
            try {
                if (attached) {
                    wm.updateViewLayout(view, params)
                } else {
                    wm.addView(view, params)
                    attached = true
                }
            } catch (_: Exception) {
                attached = false
            }
        }

        fun hide() {
            if (!attached) return
            try {
                wm.removeView(view)
            } catch (_: Exception) {
                // Already detached.
            }
            attached = false
        }
    }

    private class ToastView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private var percent = 0

        fun setPercent(value: Int) {
            percent = value
            invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = (64 * density).roundToInt()
            val h = (34 * density).roundToInt()
            setMeasuredDimension(w, h)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#EB12131A")
            canvas.drawRoundRect(rect, height / 2f, height / 2f, paint)
            paint.color = Color.WHITE
            paint.textSize = 14 * density
            paint.textAlign = Paint.Align.CENTER
            val text = "$percent%"
            val baseline = height / 2f - (paint.descent() + paint.ascent()) / 2f
            canvas.drawText(text, width / 2f, baseline, paint)
        }
    }
}