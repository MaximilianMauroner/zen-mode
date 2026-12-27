package com.maxmauroner.zenguard

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView

internal class RemainingTimeOverlay(
  private val service: AccessibilityService,
  private val enabled: () -> Boolean,
  private val readRemainingMs: () -> Long?,
) {
  private val manager = service.getSystemService(WindowManager::class.java)
  private val handler = Handler(Looper.getMainLooper())
  private val tick = Runnable { refresh() }
  private var root: TextView? = null

  private var announcedOneMinute = false

  fun refresh() {
    if (!enabled()) {
      stop()
      return
    }
    val remainingMs = readRemainingMs()
    if (remainingMs == null) hide() else show(remainingMs)
    handler.removeCallbacks(tick)
    val untilNextSecond = remainingMs?.rem(1_000L)?.takeIf { it > 0L } ?: 1_000L
    handler.postDelayed(tick, untilNextSecond)
  }

  fun ownsWindow(windowId: Int): Boolean =
    windowId >= 0 && root?.createAccessibilityNodeInfo()?.windowId == windowId

  fun stop() {
    handler.removeCallbacks(tick)
    hide()
  }

  private fun show(remainingMs: Long) {
    val label = service.getString(R.string.zen_guard_remaining_time, formatAvailabilityCountdown(remainingMs))
    val existing = root
    if (existing != null) {
      if (existing.text.toString() != label) existing.text = label
      announceIfNeeded(existing, remainingMs)
      return
    }
    val view = TextView(service).apply {
      text = label
      textSize = 14f
      setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
      setTextColor(service.getColor(R.color.zen_copy))
      setPadding(dp(10), dp(5), dp(10), dp(5))
      alpha = 0.8f
      background = GradientDrawable().apply {
        cornerRadius = dp(20).toFloat()
        setColor(service.getColor(R.color.zen_night))
      }
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    val params = WindowManager.LayoutParams(
      WindowManager.LayoutParams.WRAP_CONTENT,
      WindowManager.LayoutParams.WRAP_CONTENT,
      WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
      PixelFormat.TRANSLUCENT,
    ).apply {
      gravity = Gravity.TOP or Gravity.END
      x = dp(12)
      y = dp(8)
    }
    root = view
    view.doOnFirstAttach { if (root === view) announceIfNeeded(view, remainingMs) }
    try {
      manager.addView(view, params)
    } catch (_: RuntimeException) {
      // Android can reject the window when the service or display disconnects.
      hide()
    }
  }

  private fun announceIfNeeded(view: TextView, remainingMs: Long) {
    if (remainingMs > 60_000L) announcedOneMinute = false
    if (view.isAttachedToWindow && remainingMs in 1L..60_000L && !announcedOneMinute) {
      announcedOneMinute = true
      view.announceForAccessibility(view.text)
    }
  }

  private fun hide() {
    announcedOneMinute = false
    val old = root ?: return
    root = null
    try {
      manager.removeView(old)
    } catch (_: IllegalArgumentException) {
      // Android can detach the window during service teardown.
    }
  }

  private fun dp(value: Int) = (value * service.resources.displayMetrics.density).toInt()
}
