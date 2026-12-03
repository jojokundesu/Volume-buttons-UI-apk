package com.volumebuttonsui.app

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lazily builds the full-screen quick panel as a pure WindowManager overlay.
 * No Activity is ever launched, so the app underneath never loses focus.
 */
class QuickPanelController(
    private val service: VolumeEdgeAccessibilityService,
    private val prefs: PrefsManager
) {
    var onDismissed: (() -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null

    private val context: Context = service
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val brightness = BrightnessHelper(context)
    private val volume = VolumeHelper(context)
    private val density = context.resources.displayMetrics.density

    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var scrim: View? = null
    private var controlsRoot: View? = null
    private var mainGroup: View? = null
    private var mixerGroup: View? = null
    private var brightnessPill: VerticalPillSliderView? = null
    private var volumePill: VerticalPillSliderView? = null
    private var autoChip: ChipView? = null
    private var soundTile: SquircleTileView? = null
    private var expandButton: IconCapsuleView? = null
    private var volumeBadge: TextView? = null

    private val fadeTargets = mutableListOf<View>()
    private val streamPills = LinkedHashMap<Int, VerticalPillSliderView>()

    private var volumeReceiver: BroadcastReceiver? = null
    private var showing = false
    private var expanded = false
    private var previewMode = false
    private var blurActive = false
    private var currentStream = AudioManager.STREAM_MUSIC

    val isShowing: Boolean get() = showing

    private fun dp(value: Float): Int = (value * density).roundToInt()

    fun show() {
        if (showing) return
        showing = true
        fadeTargets.clear()
        streamPills.clear()

        val landscape = context.resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        blurActive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            wm.isCrossWindowBlurEnabled

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.START
        p.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (blurActive) {
            p.flags = p.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            p.blurBehindRadius = 64
        }
        params = p

        val rootView = FrameLayout(context)
        val scrimView = View(context)
        scrimView.setBackgroundColor(
            Color.parseColor(if (blurActive) "#4D000000" else "#BD0B0C12")
        )
        rootView.addView(
            scrimView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        scrim = scrimView

        buildControls(rootView, landscape)
        rootView.setOnClickListener { dismiss() }
        root = rootView

        try {
            wm.addView(rootView, p)
        } catch (_: Exception) {
            // Some OEM builds reject blur-behind on accessibility overlays.
            // Retry once with the safe translucent scrim.
            if (blurActive) {
                blurActive = false
                p.flags = p.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                p.blurBehindRadius = 0
                scrimView.setBackgroundColor(Color.parseColor("#BD0B0C12"))
                try {
                    wm.addView(rootView, p)
                } catch (_: Exception) {
                    showing = false
                    root = null
                    return
                }
            } else {
                showing = false
                root = null
                return
            }
        }

        scrimView.alpha = 0f
        scrimView.animate().alpha(1f).setDuration(160L).start()
        controlsRoot?.alpha = 0f
        controlsRoot?.scaleX = 0.94f
        controlsRoot?.scaleY = 0.94f
        controlsRoot?.animate()
            ?.alpha(1f)
            ?.scaleX(1f)
            ?.scaleY(1f)
            ?.setDuration(160L)
            ?.start()

        registerVolumeReceiver()
        refreshAll()
    }

    private fun buildControls(rootView: FrameLayout, landscape: Boolean) {
        val content = LinearLayout(context)
        content.orientation = LinearLayout.VERTICAL
        content.gravity = Gravity.CENTER
        controlsRoot = content

        val main = LinearLayout(context)
        main.orientation = LinearLayout.VERTICAL
        main.gravity = Gravity.CENTER
        mainGroup = main

        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER

        val pillWidth = dp(if (landscape) 66f else 74f)
        val pillHeight = dp(if (landscape) 148f else 180f)
        val pillGap = dp(if (landscape) 14f else 18f)

        // Brightness column
        val brightColumn = LinearLayout(context)
        brightColumn.orientation = LinearLayout.VERTICAL
        brightColumn.gravity = Gravity.CENTER_HORIZONTAL
        val bp = VerticalPillSliderView(context)
        bp.icon = PillIcon.SUN
        bp.value = brightness.readNormalized()
        bp.onDragState = { dragging ->
            if (dragging) {
                if (!brightness.canWrite()) {
                    Toast.makeText(
                        context,
                        "Grant Modify System Settings to change brightness",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    brightness.setAuto(false)
                    updateAutoChip()
                }
            }
            setBrightnessPreview(dragging)
        }
        bp.onValueChanged = { value, fromUser ->
            if (fromUser && brightness.canWrite()) brightness.writeNormalized(value)
        }
        brightnessPill = bp
        brightColumn.addView(bp, LinearLayout.LayoutParams(pillWidth, pillHeight))

        val auto = ChipView(context, "AUTO")
        auto.active = brightness.isAuto()
        auto.setOnClickListener { toggleAutoBrightness() }
        autoChip = auto
        val autoLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        autoLp.topMargin = dp(10f)
        brightColumn.addView(auto, autoLp)
        fadeTargets.add(auto)

        // Volume column
        val volumeColumn = LinearLayout(context)
        volumeColumn.orientation = LinearLayout.VERTICAL
        volumeColumn.gravity = Gravity.CENTER_HORIZONTAL
        val vp = VerticalPillSliderView(context)
        vp.icon = PillIcon.SPEAKER
        vp.steps = volume.maxStep(currentStream)
        vp.value = volume.read(currentStream)
        vp.muted = volume.isMuted(currentStream)
        vp.onValueChanged = { value, fromUser ->
            if (fromUser) {
                volume.writeFromFloat(currentStream, value)
                vp.muted = value <= 0.001f
            }
        }
        vp.onStep = { stepHaptic(vp) }
        volumePill = vp
        volumeColumn.addView(vp, LinearLayout.LayoutParams(pillWidth, pillHeight))

        val expand = IconCapsuleView(context, CapsuleIcon.DOTS)
        expand.setOnClickListener { showMixer(true) }
        expandButton = expand
        val expandLp = LinearLayout.LayoutParams(dp(56f), dp(32f))
        expandLp.topMargin = dp(10f)
        volumeColumn.addView(expand, expandLp)
        fadeTargets.add(expand)
        fadeTargets.add(vp)

        val brightLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        brightLp.rightMargin = pillGap
        row.addView(brightColumn, brightLp)
        row.addView(
            volumeColumn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        main.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // Tile row
        val tileRow = LinearLayout(context)
        tileRow.orientation = LinearLayout.HORIZONTAL
        tileRow.gravity = Gravity.CENTER
        val tileWidth = dp(if (landscape) 66f else 74f)
        val tileHeight = dp(if (landscape) 58f else 68f)

        val sound = SquircleTileView(context)
        sound.kind = SquircleTileView.Kind.RING
        sound.setOnClickListener {
            volume.cycleRingerMode()
            updateSoundTile()
        }
        soundTile = sound
        val soundLp = LinearLayout.LayoutParams(tileWidth, tileHeight)
        soundLp.rightMargin = dp(14f)
        tileRow.addView(sound, soundLp)
        fadeTargets.add(sound)

        val shot = SquircleTileView(context)
        shot.kind = SquircleTileView.Kind.CAMERA
        shot.setOnClickListener { captureScreenshot() }
        val shotLp = LinearLayout.LayoutParams(tileWidth, tileHeight)
        tileRow.addView(shot, shotLp)
        fadeTargets.add(shot)

        val tileRowLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        tileRowLp.topMargin = dp(if (landscape) 10f else 16f)
        main.addView(tileRow, tileRowLp)
        content.addView(
            main,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val mixer = buildMixer(landscape)
        mixerGroup = mixer
        mixer.visibility = View.GONE
        content.addView(
            mixer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        rootView.addView(
            content,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        val gear = GearView(context)
        gear.setOnClickListener {
            onOpenSettings?.invoke()
            dismiss(animated = false)
        }
        val gearLp = FrameLayout.LayoutParams(dp(36f), dp(36f), Gravity.TOP or Gravity.END)
        gearLp.topMargin = dp(20f)
        gearLp.rightMargin = dp(20f)
        rootView.addView(gear, gearLp)
        fadeTargets.add(gear)

        // Quick ColorOS volume-engine probe. The result badge only appears
        // when every background method is blocked by the OS.
        val testButton = TextView(context)
        testButton.text = "VOL TEST"
        testButton.textSize = 9f
        testButton.setTextColor(Color.parseColor("#E6FFFFFF"))
        testButton.setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        val testBg = GradientDrawable()
        testBg.shape = GradientDrawable.RECTANGLE
        testBg.cornerRadius = dp(14f).toFloat()
        testBg.setColor(Color.parseColor("#33000000"))
        testButton.background = testBg
        testButton.isClickable = true
        testButton.setOnClickListener { runVolumeCompatibilityTest() }
        val testLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START
        )
        testLp.topMargin = dp(20f)
        testLp.leftMargin = dp(20f)
        rootView.addView(testButton, testLp)
        fadeTargets.add(testButton)

        val badge = TextView(context)
        badge.textSize = 11f
        badge.maxWidth = dp(300f)
        badge.setTextColor(Color.parseColor("#FFB020"))
        badge.setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        val badgeBg = GradientDrawable()
        badgeBg.shape = GradientDrawable.RECTANGLE
        badgeBg.cornerRadius = dp(14f).toFloat()
        badgeBg.setColor(Color.parseColor("#E612131A"))
        badge.background = badgeBg
        badge.visibility = View.GONE
        val badgeLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        )
        badgeLp.bottomMargin = dp(48f)
        rootView.addView(badge, badgeLp)
        volumeBadge = badge
    }

    private fun buildMixer(landscape: Boolean): View {
        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL
        column.gravity = Gravity.CENTER_HORIZONTAL

        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER

        val pillWidth = dp(if (landscape) 56f else 62f)
        val pillHeight = dp(if (landscape) 116f else 150f)
        val gap = dp(if (landscape) 8f else 12f)
        val streams = listOf(
            AudioManager.STREAM_MUSIC to "Media",
            AudioManager.STREAM_RING to "Ring",
            AudioManager.STREAM_ALARM to "Alarm",
            AudioManager.STREAM_VOICE_CALL to "Call"
        )

        streams.forEachIndexed { index, (stream, label) ->
            val item = LinearLayout(context)
            item.orientation = LinearLayout.VERTICAL
            item.gravity = Gravity.CENTER_HORIZONTAL

            val pill = VerticalPillSliderView(context)
            pill.icon = PillIcon.SPEAKER
            pill.steps = volume.maxStep(stream)
            pill.value = volume.read(stream)
            pill.muted = volume.isMuted(stream)
            pill.onValueChanged = { value, fromUser ->
                if (fromUser) {
                    volume.writeFromFloat(stream, value)
                    pill.muted = value <= 0.001f
                }
            }
            pill.onStep = { stepHaptic(pill) }
            streamPills[stream] = pill
            item.addView(pill, LinearLayout.LayoutParams(pillWidth, pillHeight))

            val tv = TextView(context)
            tv.text = label
            tv.setTextColor(Color.parseColor("#E6FFFFFF"))
            tv.textSize = 11f
            tv.gravity = Gravity.CENTER
            val tvLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            tvLp.topMargin = dp(8f)
            item.addView(tv, tvLp)

            val itemLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (index < streams.size - 1) itemLp.rightMargin = gap
            row.addView(item, itemLp)
        }
        column.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val back = IconCapsuleView(context, CapsuleIcon.BACK)
        back.setOnClickListener { showMixer(false) }
        val backLp = LinearLayout.LayoutParams(dp(72f), dp(34f))
        backLp.topMargin = dp(16f)
        column.addView(back, backLp)
        return column
    }

    private fun showMixer(show: Boolean) {
        if (expanded == show) return
        expanded = show
        mainGroup?.visibility = if (show) View.GONE else View.VISIBLE
        mixerGroup?.visibility = if (show) View.VISIBLE else View.GONE
        if (show) {
            mixerGroup?.alpha = 0f
            mixerGroup?.animate()?.alpha(1f)?.setDuration(120L)?.start()
            refreshVolumes()
        } else {
            mainGroup?.alpha = 0f
            mainGroup?.animate()?.alpha(1f)?.setDuration(120L)?.start()
        }
    }

    private fun toggleAutoBrightness() {
        if (!brightness.canWrite()) {
            Toast.makeText(
                context,
                "Grant Modify System Settings to change brightness",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        brightness.setAuto(!brightness.isAuto())
        updateAutoChip()
    }

    private fun updateAutoChip() {
        autoChip?.active = brightness.isAuto()
    }

    private fun updateSoundTile() {
        soundTile?.kind = when (volume.ringerMode()) {
            AudioManager.RINGER_MODE_VIBRATE -> SquircleTileView.Kind.VIBRATE
            AudioManager.RINGER_MODE_SILENT -> SquircleTileView.Kind.SILENT
            else -> SquircleTileView.Kind.RING
        }
    }

    private fun stepHaptic(view: View) {
        if (prefs.haptic) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun setBrightnessPreview(active: Boolean) {
        if (previewMode == active) return
        previewMode = active
        val p = params
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurActive && p != null) {
            p.blurBehindRadius = if (active) 0 else 64
            try {
                wm.updateViewLayout(root, p)
            } catch (_: Exception) {
                // View may be mid-detach.
            }
        }
        val duration = if (active) 110L else 150L
        val target = if (active) 0f else 1f
        scrim?.animate()?.alpha(target)?.setDuration(duration)?.start()
        fadeTargets.forEach { targetView ->
            targetView.animate().alpha(target).setDuration(duration).start()
        }
    }

    private fun registerVolumeReceiver() {
        if (volumeReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    "android.media.RINGER_MODE_CHANGED_ACTION" -> updateSoundTile()
                    else -> refreshVolumes()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction("android.media.RINGER_MODE_CHANGED_ACTION")
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        volumeReceiver = receiver
    }

    private fun unregisterVolumeReceiver() {
        val receiver = volumeReceiver ?: return
        try {
            context.unregisterReceiver(receiver)
        } catch (_: Exception) {
            // Already unregistered.
        }
        volumeReceiver = null
    }

    private fun refreshAll() {
        brightnessPill?.value = brightness.readNormalized()
        updateAutoChip()
        currentStream = volume.activeStream()
        volumePill?.steps = volume.maxStep(currentStream)
        volumePill?.value = volume.read(currentStream)
        volumePill?.muted = volume.isMuted(currentStream)
        updateSoundTile()
        refreshVolumes()
    }

    private fun refreshVolumes() {
        volumePill?.let { pill ->
            if (!pill.isDragging) {
                pill.steps = volume.maxStep(currentStream)
                pill.value = volume.read(currentStream)
                pill.muted = volume.isMuted(currentStream)
            }
        }
        streamPills.forEach { (stream, pill) ->
            if (!pill.isDragging) {
                pill.steps = volume.maxStep(stream)
                pill.value = volume.read(stream)
                pill.muted = volume.isMuted(stream)
            }
        }
    }

    private fun runVolumeCompatibilityTest() {
        Thread {
            val result = volume.testBackgroundVolume()
            handler.post {
                if (!showing) return@post
                if (result.success) {
                    volumeBadge?.visibility = View.GONE
                    Toast.makeText(
                        context,
                        "Active Engine: ${result.methodName} — Moved ${result.before} → ${result.after}",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    volumeBadge?.text =
                        "All volume engines blocked — change engine in settings"
                    volumeBadge?.visibility = View.VISIBLE
                }
            }
        }.start()
    }

    fun captureScreenshot() {
        if (!showing) return
        // Tear the overlay down instantly so the capture is photobomb-free.
        teardown()
        service.setEdgeHandleVisible(false)
        handler.postDelayed({
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
        }, 240L)
        handler.postDelayed({
            service.setEdgeHandleVisible(true)
        }, 590L)
    }

    fun dismiss(animated: Boolean = true) {
        val current = root
        if (current == null || !showing) {
            teardown()
            return
        }
        if (animated) {
            current.animate().alpha(0f).setDuration(130L)
                .withEndAction { teardown() }.start()
        } else {
            teardown()
        }
    }

    private fun teardown() {
        if (!showing && root == null) return
        showing = false
        unregisterVolumeReceiver()
        handler.removeCallbacksAndMessages(null)
        try {
            root?.let { wm.removeView(it) }
        } catch (_: Exception) {
            // Already detached.
        }
        root = null
        params = null
        scrim = null
        controlsRoot = null
        mainGroup = null
        mixerGroup = null
        brightnessPill = null
        volumePill = null
        autoChip = null
        soundTile = null
        expandButton = null
        volumeBadge = null
        fadeTargets.clear()
        streamPills.clear()
        expanded = false
        previewMode = false
        onDismissed?.invoke()
    }

    // ------------------------------------------------------------------
    // Small custom-drawn controls
    // ------------------------------------------------------------------

    private class ChipView(context: Context, private val label: String) : View(context) {
        var active: Boolean = false
            set(value) {
                field = value
                invalidate()
            }

        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        init {
            isClickable = true
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                (58 * density).roundToInt(),
                (30 * density).roundToInt()
            )
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            paint.style = Paint.Style.FILL
            paint.color = if (active) Color.WHITE else Color.parseColor("#33000000")
            canvas.drawRoundRect(rect, height / 2f, height / 2f, paint)
            paint.color = if (active) Color.parseColor("#1C1C1E")
            else Color.parseColor("#E6FFFFFF")
            paint.textSize = 11 * density
            paint.textAlign = Paint.Align.CENTER
            paint.isFakeBoldText = true
            val baseline = height / 2f - (paint.descent() + paint.ascent()) / 2f
            canvas.drawText(label, width / 2f, baseline, paint)
        }
    }

    private enum class CapsuleIcon { DOTS, BACK }

    private class IconCapsuleView(context: Context, private val icon: CapsuleIcon) : View(context) {
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        init {
            isClickable = true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#33000000")
            canvas.drawRoundRect(rect, height / 2f, height / 2f, paint)
            paint.color = Color.parseColor("#E6FFFFFF")
            val cx = width / 2f
            val cy = height / 2f
            when (icon) {
                CapsuleIcon.DOTS -> {
                    val r = 2.2f * density
                    canvas.drawCircle(cx - 8 * density, cy, r, paint)
                    canvas.drawCircle(cx, cy, r, paint)
                    canvas.drawCircle(cx + 8 * density, cy, r, paint)
                }
                CapsuleIcon.BACK -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2f * density
                    paint.strokeCap = Paint.Cap.ROUND
                    val len = 7 * density
                    canvas.drawLine(cx - len, cy, cx + len, cy, paint)
                    canvas.drawLine(cx - len, cy, cx - len + 5 * density, cy - 5 * density, paint)
                    canvas.drawLine(cx - len, cy, cx - len + 5 * density, cy + 5 * density, paint)
                    paint.style = Paint.Style.FILL
                }
            }
        }
    }

    private class GearView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            isClickable = true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val outer = 10f * density
            val inner = 4.2f * density
            val toothW = 4f * density
            val toothH = 4.5f * density
            val gear = Path()
            gear.fillType = Path.FillType.EVEN_ODD
            val tooth = Path()
            tooth.addRect(
                RectF(cx - toothW / 2f, cy - outer - 1f, cx + toothW / 2f, cy - outer + toothH),
                Path.Direction.CW
            )
            val matrix = Matrix()
            for (i in 0 until 8) {
                matrix.reset()
                matrix.setRotate(i * 45f, cx, cy)
                val rotated = Path(tooth)
                rotated.transform(matrix)
                gear.addPath(rotated)
            }
            gear.addCircle(cx, cy, outer - 2f * density, Path.Direction.CW)
            gear.addCircle(cx, cy, inner, Path.Direction.CW)
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#99FFFFFF")
            canvas.drawPath(gear, paint)
        }
    }

    private class SquircleTileView(context: Context) : View(context) {
        enum class Kind { RING, VIBRATE, SILENT, CAMERA }

        var kind: Kind = Kind.RING
            set(value) {
                field = value
                invalidate()
            }

        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        init {
            isClickable = true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val radius = 22f * density
            rect.set(0f, 0f, w, h)
            val silent = kind == Kind.SILENT
            paint.style = Paint.Style.FILL
            paint.color = when (kind) {
                Kind.SILENT -> Color.WHITE
                Kind.VIBRATE -> Color.parseColor("#40FFFFFF")
                else -> Color.parseColor("#33000000")
            }
            canvas.drawRoundRect(rect, radius, radius, paint)

            val contentColor = if (silent) Color.parseColor("#1C1C1E")
            else Color.parseColor("#E6FFFFFF")
            val cx = w / 2f
            val cy = h * 0.40f
            val size = min(w, h) * 0.42f
            when (kind) {
                Kind.CAMERA -> drawCamera(canvas, cx, cy, size, contentColor)
                Kind.VIBRATE -> drawBell(canvas, cx, cy, size, contentColor, vibrate = true, slash = false)
                Kind.SILENT -> drawBell(canvas, cx, cy, size, contentColor, vibrate = false, slash = true)
                Kind.RING -> drawBell(canvas, cx, cy, size, contentColor, vibrate = false, slash = false)
            }

            paint.style = Paint.Style.FILL
            paint.color = contentColor
            paint.textSize = 10f * density
            paint.textAlign = Paint.Align.CENTER
            paint.isFakeBoldText = false
            val label = when (kind) {
                Kind.RING -> "Ring"
                Kind.VIBRATE -> "Vibrate"
                Kind.SILENT -> "Silent"
                Kind.CAMERA -> "Shot"
            }
            canvas.drawText(label, w / 2f, h * 0.84f, paint)
        }

        private fun drawBell(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            size: Float,
            color: Int,
            vibrate: Boolean,
            slash: Boolean
        ) {
            paint.style = Paint.Style.FILL
            paint.color = color
            val body = Path()
            body.moveTo(cx - size * 0.34f, cy + size * 0.22f)
            body.cubicTo(
                cx - size * 0.30f, cy - size * 0.02f,
                cx - size * 0.26f, cy - size * 0.28f,
                cx, cy - size * 0.32f
            )
            body.cubicTo(
                cx + size * 0.26f, cy - size * 0.28f,
                cx + size * 0.30f, cy - size * 0.02f,
                cx + size * 0.34f, cy + size * 0.22f
            )
            body.close()
            canvas.drawPath(body, paint)
            canvas.drawCircle(cx, cy + size * 0.30f, size * 0.08f, paint)
            canvas.drawCircle(cx, cy - size * 0.37f, size * 0.05f, paint)

            if (vibrate) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = size * 0.07f
                paint.strokeCap = Paint.Cap.ROUND
                for (i in -1..1 step 2) {
                    val x = cx + i * size * 0.48f
                    canvas.drawLine(
                        x, cy - size * 0.18f,
                        x, cy + size * 0.18f,
                        paint
                    )
                }
                paint.style = Paint.Style.FILL
            }
            if (slash) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = size * 0.09f
                paint.strokeCap = Paint.Cap.ROUND
                canvas.drawLine(
                    cx - size * 0.40f, cy - size * 0.40f,
                    cx + size * 0.40f, cy + size * 0.40f,
                    paint
                )
                paint.style = Paint.Style.FILL
            }
        }

        private fun drawCamera(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            size: Float,
            color: Int
        ) {
            paint.style = Paint.Style.FILL
            paint.color = color
            val bodyRect = RectF(
                cx - size * 0.42f,
                cy - size * 0.20f,
                cx + size * 0.42f,
                cy + size * 0.30f
            )
            canvas.drawRoundRect(bodyRect, size * 0.10f, size * 0.10f, paint)
            canvas.drawRoundRect(
                RectF(
                    cx - size * 0.18f,
                    cy - size * 0.32f,
                    cx + size * 0.18f,
                    cy - size * 0.16f
                ),
                size * 0.05f,
                size * 0.05f,
                paint
            )
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = size * 0.07f
            paint.color = if (kind == Kind.SILENT) Color.WHITE else Color.parseColor("#1C1C1E")
            canvas.drawCircle(cx, cy + size * 0.03f, size * 0.15f, paint)
            paint.style = Paint.Style.FILL
        }
    }
}