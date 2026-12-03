package com.volumebuttonsui.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var prefs: PrefsManager

    private lateinit var statusBadge: TextView
    private lateinit var accessibilityStatus: TextView
    private lateinit var writeStatus: TextView
    private lateinit var dndStatus: TextView
    private lateinit var batteryStatus: TextView

    private lateinit var leftButton: Button
    private lateinit var rightButton: Button
    private lateinit var lengthLabel: TextView
    private lateinit var thicknessLabel: TextView
    private lateinit var positionLabel: TextView
    private lateinit var opacityLabel: TextView
    private lateinit var lengthSeek: SeekBar
    private lateinit var thicknessSeek: SeekBar
    private lateinit var positionSeek: SeekBar
    private lateinit var opacitySeek: SeekBar

    private lateinit var tapSwitch: Switch
    private lateinit var slideSwitch: Switch
    private lateinit var longPressSwitch: Switch
    private lateinit var hapticSwitch: Switch
    private lateinit var volumeTestStatus: TextView
    private val volumeMethodRows = mutableListOf<Pair<VolumeMethod, TextView>>()

    private val swatches = mutableListOf<Pair<View, String>>()

    private val accent = Color.parseColor("#B8298A")
    private val cardColor = Color.parseColor("#191B24")
    private val secondaryText = Color.parseColor("#9AA0AE")
    private val green = Color.parseColor("#34C759")
    private val amber = Color.parseColor("#FFB020")

    private fun dp(value: Float): Int =
        (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsManager.get(this)
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
        syncSwitches()
    }

    private fun buildUi() {
        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#0E0F14"))
        scroll.isFillViewport = true
        val container = LinearLayout(this)
        container.orientation = LinearLayout.VERTICAL
        container.setPadding(dp(20f), dp(24f), dp(20f), dp(32f))
        scroll.addView(
            container,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )

        val title = label("volume buttons UI", 26f, Color.WHITE, bold = true)
        container.addView(title)
        val subtitle = label(
            "Edge volume, brightness and quick controls",
            13f,
            secondaryText,
            bold = false
        )
        subtitle.setPadding(0, dp(4f), 0, dp(18f))
        container.addView(subtitle)

        // Service status card
        val statusCard = card()
        val statusRow = LinearLayout(this)
        statusRow.orientation = LinearLayout.HORIZONTAL
        statusRow.gravity = Gravity.CENTER_VERTICAL
        statusBadge = badge("NEEDS SETUP", amber)
        statusRow.addView(statusBadge)
        val statusText = label("  Accessibility service", 14f, Color.WHITE, bold = false)
        statusRow.addView(statusText)
        statusCard.addView(statusRow)
        container.addView(statusCard)

        // Permissions
        container.addView(sectionTitle("Permissions"))
        val permissionsCard = card()

        val (accStatus, accButtons) = permissionBlock(
            permissionsCard,
            "1. Accessibility Service (Required)",
            "Shows the edge handle and quick panel over other apps."
        )
        accessibilityStatus = accStatus
        val accSettings = actionButton("Open Accessibility Settings") {
            safeStart(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        accButtons.addView(accSettings)
        val restrictedNote = label(
            "Sideloaded APK on Android 13+? If the toggle is greyed out, tap " +
                "'App Info' → ⋮ (top-right) → Allow restricted settings.",
            12f,
            secondaryText,
            bold = false
        )
        restrictedNote.setPadding(0, dp(10f), 0, dp(6f))
        permissionsCard.addView(restrictedNote)
        permissionsCard.addView(
            actionButton("Open App Info") {
                safeStart(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        )

        val (wStatus, wButtons) = permissionBlock(
            permissionsCard,
            "2. Modify System Settings (Required for Brightness)",
            "Writes the system brightness slider value."
        )
        writeStatus = wStatus
        wButtons.addView(
            actionButton("Allow") {
                safeStart(
                    Intent(
                        Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
        )

        val (dStatus, dButtons) = permissionBlock(
            permissionsCard,
            "3. Do Not Disturb Access (Required for Silent Mode)",
            "Lets Silent mode change the ringer without crashing."
        )
        dndStatus = dStatus
        dButtons.addView(
            actionButton("Allow") {
                safeStart(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            }
        )

        val (bStatus, bButtons) = permissionBlock(
            permissionsCard,
            "4. Keep Alive / Battery Optimization",
            "Recommended on Realme UI so the edge service is not killed."
        )
        batteryStatus = bStatus
        bButtons.addView(
            actionButton("Allow") {
                val request = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
                if (!safeStart(request)) {
                    safeStart(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        )
        container.addView(permissionsCard)

        // ColorOS / Realme UI background volume compatibility
        container.addView(sectionTitle("Volume Compatibility (Realme / ColorOS)"))
        val volumeCard = card()
        val volumeInfo = label(
            "If ColorOS ignores background media volume, pick another engine. " +
                "Auto tries each method and locks onto the first one that moves STREAM_MUSIC.",
            12f,
            secondaryText,
            bold = false
        )
        volumeInfo.setPadding(0, 0, 0, dp(8f))
        volumeCard.addView(volumeInfo)

        volumeMethodRows.clear()
        VolumeMethod.values().forEach { method ->
            val row = TextView(this)
            row.text = method.label
            row.textSize = 13f
            row.setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            row.isClickable = true
            row.setOnClickListener {
                prefs.volumeMethod = method.prefValue
                updateVolumeMethodRows()
            }
            val rowLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            rowLp.topMargin = dp(6f)
            volumeCard.addView(row, rowLp)
            volumeMethodRows.add(method to row)
        }
        updateVolumeMethodRows()

        volumeCard.addView(
            actionButton("Test Background Volume") { runVolumeCompatibilityTest() }
        )
        volumeTestStatus = label("Not tested yet.", 12f, secondaryText, bold = false)
        volumeTestStatus.setPadding(0, dp(10f), 0, 0)
        volumeCard.addView(volumeTestStatus)
        container.addView(volumeCard)

        // Edge customization
        container.addView(sectionTitle("Edge Slider"))
        val customCard = card()

        customCard.addView(label("Edge side", 14f, Color.WHITE, bold = true))
        val sideRow = LinearLayout(this)
        sideRow.orientation = LinearLayout.HORIZONTAL
        sideRow.setPadding(0, dp(8f), 0, dp(8f))
        leftButton = segmentButton("Left") { setSide("left") }
        rightButton = segmentButton("Right") { setSide("right") }
        sideRow.addView(
            leftButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val sideSpacer = View(this)
        sideRow.addView(sideSpacer, LinearLayout.LayoutParams(dp(10f), 1))
        sideRow.addView(
            rightButton,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        customCard.addView(sideRow)
        updateSideButtons()

        lengthLabel = label("", 13f, secondaryText, bold = false)
        lengthSeek = seekBar(48, 300, prefs.lengthDp) { value ->
            prefs.lengthDp = value
            updateCustomLabels()
        }
        customCard.addView(lengthLabel)
        customCard.addView(lengthSeek)

        thicknessLabel = label("", 13f, secondaryText, bold = false)
        thicknessSeek = seekBar(2, 12, prefs.thicknessDp) { value ->
            prefs.thicknessDp = value
            updateCustomLabels()
        }
        customCard.addView(thicknessLabel)
        customCard.addView(thicknessSeek)

        positionLabel = label("", 13f, secondaryText, bold = false)
        positionSeek = seekBar(10, 90, prefs.positionPct) { value ->
            prefs.positionPct = value
            updateCustomLabels()
        }
        customCard.addView(positionLabel)
        customCard.addView(positionSeek)

        opacityLabel = label("", 13f, secondaryText, bold = false)
        opacitySeek = seekBar(15, 100, prefs.opacityPct) { value ->
            prefs.opacityPct = value
            updateCustomLabels()
        }
        customCard.addView(opacityLabel)
        customCard.addView(opacitySeek)
        updateCustomLabels()

        customCard.addView(label("Color", 14f, Color.WHITE, bold = true))
        buildSwatches(customCard)

        val hexRow = LinearLayout(this)
        hexRow.orientation = LinearLayout.HORIZONTAL
        hexRow.gravity = Gravity.CENTER_VERTICAL
        val hexInput = EditText(this)
        hexInput.hint = "#RRGGBB"
        hexInput.setHintTextColor(Color.parseColor("#5C6270"))
        hexInput.setTextColor(Color.WHITE)
        hexInput.textSize = 14f
        hexInput.maxLines = 1
        hexInput.setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        hexInput.background = rounded(Color.parseColor("#242733"), 10f)
        hexRow.addView(
            hexInput,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val apply = actionButton("Apply") {
            val value = hexInput.text.toString().trim()
            if (PrefsManager.isValidHex(value)) {
                prefs.colorHex = value
                updateSwatchSelection()
                Toast.makeText(this, "Color applied", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Enter a color like #B8298A", Toast.LENGTH_SHORT).show()
            }
        }
        val applyLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        applyLp.leftMargin = dp(10f)
        hexRow.addView(apply, applyLp)
        val hexRowLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        hexRowLp.topMargin = dp(12f)
        customCard.addView(hexRow, hexRowLp)
        container.addView(customCard)

        // Gestures
        container.addView(sectionTitle("Gestures"))
        val gestureCard = card()
        val alwaysRow = LinearLayout(this)
        alwaysRow.orientation = LinearLayout.HORIZONTAL
        alwaysRow.gravity = Gravity.CENTER_VERTICAL
        val alwaysText = label(
            "Swipe Inward → Open Quick Panel",
            14f,
            Color.WHITE,
            bold = false
        )
        alwaysRow.addView(
            alwaysText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        alwaysRow.addView(badge("ALWAYS ON", accent))
        gestureCard.addView(alwaysRow)

        tapSwitch = switch("Tap Edge Bar to Open Panel") { prefs.tapOpen = it }
        slideSwitch = switch("Slide Vertically on Edge Bar for Quick Volume") { prefs.slideVolume = it }
        longPressSwitch = switch("Long-Press Edge Bar for Instant Screenshot") { prefs.longPressShot = it }
        hapticSwitch = switch("Subtle Haptic Feedback") { prefs.haptic = it }
        gestureCard.addView(tapSwitch)
        gestureCard.addView(slideSwitch)
        gestureCard.addView(longPressSwitch)
        gestureCard.addView(hapticSwitch)
        syncSwitches()
        container.addView(gestureCard)

        val reset = Button(this)
        reset.text = "Reset Defaults"
        reset.setTextColor(Color.parseColor("#FF6B6B"))
        reset.isAllCaps = false
        reset.background = rounded(Color.parseColor("#24161B"), 12f)
        reset.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Reset defaults?")
                .setMessage("All edge slider and gesture settings will return to their defaults.")
                .setPositiveButton("Reset") { _, _ ->
                    prefs.reset()
                    recreate()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        val resetLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        resetLp.topMargin = dp(22f)
        container.addView(reset, resetLp)

        setContentView(scroll)
    }

    // ------------------------------------------------------------------
    // UI builders
    // ------------------------------------------------------------------

    private fun label(text: String, sizeSp: Float, color: Int, bold: Boolean): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = sizeSp
        tv.setTextColor(color)
        if (bold) tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
        return tv
    }

    private fun rounded(color: Int, radiusDp: Float): GradientDrawable {
        val drawable = GradientDrawable()
        drawable.shape = GradientDrawable.RECTANGLE
        drawable.cornerRadius = dp(radiusDp).toFloat()
        drawable.setColor(color)
        return drawable
    }

    private fun card(): LinearLayout {
        val layout = LinearLayout(this)
        layout.orientation = LinearLayout.VERTICAL
        layout.background = rounded(cardColor, 18f)
        layout.setPadding(dp(16f), dp(16f), dp(16f), dp(16f))
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(14f)
        layout.layoutParams = lp
        return layout
    }

    private fun sectionTitle(text: String): TextView {
        val tv = label(text, 13f, accent, bold = true)
        tv.isAllCaps = true
        tv.letterSpacing = 0.08f
        tv.setPadding(dp(4f), dp(10f), 0, dp(10f))
        return tv
    }

    private fun badge(text: String, color: Int): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.textSize = 10f
        tv.setTextColor(Color.WHITE)
        tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
        tv.setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
        tv.background = rounded(color, 20f)
        return tv
    }

    private fun permissionBlock(
        parent: LinearLayout,
        title: String,
        description: String
    ): Pair<TextView, LinearLayout> {
        val block = LinearLayout(this)
        block.orientation = LinearLayout.VERTICAL
        block.setPadding(0, dp(12f), 0, dp(12f))
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val titleView = label(title, 14f, Color.WHITE, bold = true)
        header.addView(
            titleView,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val status = label("OFF", 12f, amber, bold = true)
        header.addView(status)
        block.addView(header)
        val desc = label(description, 12f, secondaryText, bold = false)
        desc.setPadding(0, dp(4f), 0, dp(8f))
        block.addView(desc)
        val buttons = LinearLayout(this)
        buttons.orientation = LinearLayout.VERTICAL
        block.addView(buttons)
        parent.addView(block)
        return status to buttons
    }

    private fun actionButton(text: String, onClick: () -> Unit): Button {
        val button = Button(this)
        button.text = text
        button.isAllCaps = false
        button.textSize = 13f
        button.setTextColor(Color.WHITE)
        button.background = rounded(Color.parseColor("#262936"), 10f)
        button.setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(6f)
        button.layoutParams = lp
        button.setOnClickListener { onClick() }
        return button
    }

    private fun segmentButton(text: String, onClick: () -> Unit): Button {
        val button = Button(this)
        button.text = text
        button.isAllCaps = false
        button.textSize = 14f
        button.setOnClickListener { onClick() }
        return button
    }

    private fun updateSideButtons() {
        styleSegment(leftButton, prefs.edgeSide == "left")
        styleSegment(rightButton, prefs.edgeSide == "right")
    }

    private fun styleSegment(button: Button, selected: Boolean) {
        button.setTextColor(if (selected) Color.WHITE else secondaryText)
        button.background = rounded(
            if (selected) accent else Color.parseColor("#242733"),
            12f
        )
    }

    private fun setSide(side: String) {
        prefs.edgeSide = side
        updateSideButtons()
    }

    private fun updateVolumeMethodRows() {
        val selected = prefs.volumeMethod
        volumeMethodRows.forEach { (method, row) ->
            val active = method.prefValue == selected
            row.background = rounded(
                if (active) accent else Color.parseColor("#242733"),
                10f
            )
            row.setTextColor(if (active) Color.WHITE else secondaryText)
        }
    }

    private fun runVolumeCompatibilityTest() {
        volumeTestStatus.text = "Testing background STREAM_MUSIC…"
        Thread {
            val result = VolumeHelper(applicationContext).testBackgroundVolume()
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                volumeTestStatus.text = if (result.success) {
                    "Active Engine: ${result.methodName} — Moved ${result.before} → ${result.after}"
                } else {
                    "All methods blocked — STREAM_MUSIC stayed at ${result.before}. Try another engine."
                }
            }
        }.start()
    }

    private fun seekBar(
        min: Int,
        max: Int,
        initial: Int,
        onChange: (Int) -> Unit
    ): SeekBar {
        val seek = SeekBar(this)
        seek.max = max - min
        seek.progress = (initial - min).coerceIn(0, seek.max)
        seek.progressTintList = android.content.res.ColorStateList.valueOf(accent)
        seek.thumbTintList = android.content.res.ColorStateList.valueOf(accent)
        seek.setPadding(0, dp(6f), 0, dp(14f))
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onChange(progress + min)
            }

            override fun onStartTrackingTouch(bar: SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: SeekBar?) = Unit
        })
        return seek
    }

    private fun updateCustomLabels() {
        lengthLabel.text = "Length · ${prefs.lengthDp} dp"
        thicknessLabel.text = "Thickness · ${prefs.thicknessDp} dp"
        positionLabel.text = "Vertical position · ${prefs.positionPct}%"
        opacityLabel.text = "Opacity · ${prefs.opacityPct}%"
        updateSwatchSelection()
    }

    private fun buildSwatches(parent: LinearLayout) {
        val colors = listOf(
            "#B8298A", "#E91E63", "#FFFFFF", "#00BCD4",
            "#4CAF50", "#FF9800", "#FF3B30", "#607D8B"
        )
        var row: LinearLayout? = null
        colors.forEachIndexed { index, hex ->
            if (index % 4 == 0) {
                row = LinearLayout(this)
                row!!.orientation = LinearLayout.HORIZONTAL
                val rowLp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                rowLp.topMargin = dp(8f)
                parent.addView(row, rowLp)
            }
            val swatch = View(this)
            val drawable = GradientDrawable()
            drawable.shape = GradientDrawable.OVAL
            drawable.setColor(Color.parseColor(hex))
            swatch.background = drawable
            swatch.setOnClickListener {
                prefs.colorHex = hex
                updateSwatchSelection()
            }
            val size = dp(44f)
            val lp = LinearLayout.LayoutParams(size, size)
            lp.rightMargin = dp(12f)
            lp.bottomMargin = dp(4f)
            row!!.addView(swatch, lp)
            swatches.add(swatch to hex)
        }
        updateSwatchSelection()
    }

    private fun updateSwatchSelection() {
        val selected = prefs.colorHex.uppercase()
        swatches.forEach { (view, hex) ->
            val drawable = view.background as? GradientDrawable ?: return@forEach
            if (hex.uppercase() == selected) {
                drawable.setStroke(dp(3f), Color.WHITE)
            } else {
                drawable.setStroke(dp(1f), Color.parseColor("#33FFFFFF"))
            }
        }
    }

    private fun switch(text: String, onChange: (Boolean) -> Unit): Switch {
        val switch = Switch(this)
        switch.text = text
        switch.setTextColor(Color.WHITE)
        switch.textSize = 14f
        switch.setPadding(0, dp(12f), 0, dp(12f))
        switch.setOnCheckedChangeListener { _, checked -> onChange(checked) }
        return switch
    }

    private fun syncSwitches() {
        if (!::tapSwitch.isInitialized) return
        tapSwitch.isChecked = prefs.tapOpen
        slideSwitch.isChecked = prefs.slideVolume
        longPressSwitch.isChecked = prefs.longPressShot
        hapticSwitch.isChecked = prefs.haptic
    }

    // ------------------------------------------------------------------
    // Permission status
    // ------------------------------------------------------------------

    private fun refreshStatuses() {
        val active = isAccessibilityServiceEnabled()
        statusBadge.text = if (active) "ACTIVE" else "NEEDS SETUP"
        (statusBadge.background as? GradientDrawable)?.setColor(if (active) green else amber)
        setStatus(accessibilityStatus, active)
        setStatus(writeStatus, Settings.System.canWrite(this))
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        setStatus(dndStatus, nm.isNotificationPolicyAccessGranted)
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        setStatus(batteryStatus, pm.isIgnoringBatteryOptimizations(packageName))
    }

    private fun setStatus(view: TextView, granted: Boolean) {
        view.text = if (granted) "ON" else "OFF"
        view.setTextColor(if (granted) green else amber)
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val am = getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        if (!am.isEnabled) return false
        val expected = ComponentName(this, VolumeEdgeAccessibilityService::class.java)
        val flat = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(flat)
        while (splitter.hasNext()) {
            val component = ComponentName.unflattenFromString(splitter.next())
            if (component == expected) return true
        }
        return false
    }

    private fun safeStart(intent: Intent): Boolean {
        return try {
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}