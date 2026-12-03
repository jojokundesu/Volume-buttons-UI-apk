package com.volumebuttonsui.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.WindowManager

/**
 * Zero-activity overlay host. This service only wakes for an explicit
 * context-click event type (effectively never) and keeps one tiny edge
 * view alive; the full panel is created on demand and destroyed on close.
 */
class VolumeEdgeAccessibilityService : AccessibilityService() {

    lateinit var prefs: PrefsManager
        private set

    private lateinit var wm: WindowManager
    private var edgeHandle: EdgeHandleView? = null
    private var edgeParams: WindowManager.LayoutParams? = null
    private var panel: QuickPanelController? = null
    private var displayManager: DisplayManager? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val prefsListener: () -> Unit = { refreshEdge() }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                mainHandler.post { refreshEdge() }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = PrefsManager.get(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs.addOnChangeListener(prefsListener)
        registerDisplayListener()
        ensureEdgeHandle()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Posted so the display metrics reflect the new orientation.
        mainHandler.post { refreshEdge() }
    }

    override fun onAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }

    private fun registerDisplayListener() {
        if (displayManager != null) return
        val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
        dm.registerDisplayListener(displayListener, mainHandler)
        displayManager = dm
    }

    private fun unregisterDisplayListener() {
        displayManager?.unregisterDisplayListener(displayListener)
        displayManager = null
    }

    private fun ensureEdgeHandle() {
        if (edgeHandle != null) {
            refreshEdge()
            return
        }
        val view = EdgeHandleView(this, prefs)
        view.callbacks = object : EdgeHandleView.Callbacks {
            override fun onRequestOpenPanel() {
                openPanel()
            }

            override fun onRequestScreenshot() {
                performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            }
        }
        val params = view.buildLayoutParams()
        try {
            wm.addView(view, params)
            edgeHandle = view
            edgeParams = params
            view.attachLayoutParams(params)
        } catch (_: Exception) {
            edgeHandle = null
            edgeParams = null
        }
    }

    private fun refreshEdge() {
        val view = edgeHandle
        if (view == null) {
            if (::wm.isInitialized) ensureEdgeHandle()
            return
        }
        view.refreshFromPrefs()
    }

    private fun openPanel() {
        if (panel?.isShowing == true) return
        val controller = QuickPanelController(this, prefs)
        controller.onDismissed = { panel = null }
        controller.onOpenSettings = {
            try {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
                // No activity available to handle the intent.
            }
        }
        panel = controller
        controller.show()
    }

    fun setEdgeHandleVisible(visible: Boolean) {
        edgeHandle?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    @Suppress("DEPRECATION")
    fun screenWidthPx(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds.width()
        } else {
            val metrics = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.widthPixels
        }
    }

    @Suppress("DEPRECATION")
    fun screenHeightPx(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds.height()
        } else {
            val metrics = DisplayMetrics()
            wm.defaultDisplay.getRealMetrics(metrics)
            metrics.heightPixels
        }
    }

    @Suppress("DEPRECATION")
    fun isLandscape(): Boolean {
        val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
            dm.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: wm.defaultDisplay.rotation
        } else {
            wm.defaultDisplay.rotation
        }
        return rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
    }

    private fun teardown() {
        if (::prefs.isInitialized) {
            prefs.removeOnChangeListener(prefsListener)
        }
        unregisterDisplayListener()
        panel?.dismiss(animated = false)
        panel = null
        edgeHandle?.let { view ->
            try {
                wm.removeView(view)
            } catch (_: Exception) {
                // Already detached.
            }
        }
        edgeHandle = null
        edgeParams = null
        mainHandler.removeCallbacksAndMessages(null)
    }
}