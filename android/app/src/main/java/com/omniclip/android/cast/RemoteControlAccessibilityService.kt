package com.omniclip.android.cast

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.min

class RemoteControlAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only used for remote gesture injection & global navigation actions.
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            _isConnected.value = false
        }
        super.onDestroy()
    }

    fun executeCommand(command: RemoteInputCommand) {
        when (command.kind) {
            "tap" -> dispatchTap(command.x, command.y)
            "swipe" -> dispatchSwipe(
                x1 = command.x1,
                y1 = command.y1,
                x2 = command.x2,
                y2 = command.y2,
                durationMs = command.durationMs
            )
            "scroll" -> {
                val x1 = clamp01(command.x)
                val y1 = clamp01(command.y)
                val x2 = clamp01(x1 + command.dx)
                val y2 = clamp01(y1 + command.dy)
                dispatchSwipe(x1, y1, x2, y2, durationMs = 160L)
            }
            "nav" -> when (command.action) {
                "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            }
        }
    }

    private fun dispatchTap(normX: Double, normY: Double) {
        val (width, height) = screenDimensions()
        val px = clampCoord(normX * width, width)
        val py = clampCoord(normY * height, height)
        val path = Path().apply { moveTo(px, py) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun dispatchSwipe(
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double,
        durationMs: Long
    ) {
        val (width, height) = screenDimensions()
        val startX = clampCoord(x1 * width, width)
        val startY = clampCoord(y1 * height, height)
        val endX = clampCoord(x2 * width, width)
        val endY = clampCoord(y2 * height, height)
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val clampedDuration = durationMs.coerceIn(50L, 1200L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, clampedDuration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    @Suppress("DEPRECATION")
    private fun screenDimensions(): Pair<Float, Float> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            max(1, bounds.width()).toFloat() to max(1, bounds.height()).toFloat()
        } else {
            val point = android.graphics.Point()
            wm.defaultDisplay.getRealSize(point)
            max(1, point.x).toFloat() to max(1, point.y).toFloat()
        }
    }

    private fun clamp01(value: Double): Double = min(1.0, max(0.0, value))

    private fun clampCoord(value: Double, maxExtent: Float): Float {
        return value.toFloat().coerceIn(1f, max(1f, maxExtent - 1f))
    }

    companion object {
        @Volatile
        private var instance: RemoteControlAccessibilityService? = null

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        fun current(): RemoteControlAccessibilityService? = instance
    }
}
