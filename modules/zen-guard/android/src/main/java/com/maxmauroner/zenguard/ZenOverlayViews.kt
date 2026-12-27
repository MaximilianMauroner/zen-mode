package com.maxmauroner.zenguard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import kotlin.math.roundToInt

internal class ZenStillMarkView(context: Context) : View(context) {
  private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = dp(1.5f)
  }

  private val middlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = dp(1.5f)
  }

  private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
  }

  private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.FILL
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val size = dp(132f).toInt()
    setMeasuredDimension(size, size)
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val accent = context.getColor(R.color.zen_accent)
    val cx = width / 2f
    val cy = height / 2f

    outerPaint.color = accent
    outerPaint.alpha = 45
    canvas.drawCircle(cx, cy, dp(60f), outerPaint)

    middlePaint.color = accent
    middlePaint.alpha = 80
    canvas.drawCircle(cx, cy, dp(42f), middlePaint)

    innerPaint.color = accent
    innerPaint.alpha = 22
    canvas.drawCircle(cx, cy, dp(26f), innerPaint)

    dotPaint.color = accent
    dotPaint.alpha = 230
    canvas.drawCircle(cx, cy, dp(7f), dotPaint)
  }

  private fun dp(value: Float): Float = value * resources.displayMetrics.density
}

internal class ZenProgressRingView(context: Context) : View(context) {
  private var progressRatio = 0f

  private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = dp(2.8f)
    color = context.getColor(R.color.zen_track)
  }

  private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = dp(2.8f)
    strokeCap = Paint.Cap.ROUND
    color = context.getColor(R.color.zen_accent)
  }

  fun setProgress(ratio: Float) {
    progressRatio = ratio.coerceIn(0f, 1f)
    invalidate()
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val size = dp(22f).toInt()
    setMeasuredDimension(size, size)
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val strokeHalf = dp(1.4f)
    val rect = RectF(strokeHalf, strokeHalf, width - strokeHalf, height - strokeHalf)
    canvas.drawOval(rect, trackPaint)
    canvas.drawArc(rect, -90f, 360f * progressRatio, false, progressPaint)
  }

  private fun dp(value: Float): Float = value * resources.displayMetrics.density
}

internal fun View.setOverlayTitle(title: TextView) {
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) accessibilityPaneTitle = title.text
  doOnFirstAttach {
    // Children have bounds only after the first layout pass.
    title.post {
      if (title.isShown) title.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }
  }
}

internal fun View.overlayButtonBackground(primary: Boolean, outlined: Boolean = true): StateListDrawable {
  fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
  fun shape(focused: Boolean) = GradientDrawable().apply {
    cornerRadius = dp(16).toFloat()
    setColor(context.getColor(if (primary) R.color.zen_accent else R.color.zen_panel2))
    if (focused) {
      setStroke(dp(3), context.getColor(if (primary) R.color.zen_copy else R.color.zen_accent))
    } else if (outlined) {
      setStroke(dp(1), context.getColor(if (primary) R.color.zen_accent else R.color.zen_line2))
    }
  }
  return StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), shape(true))
    addState(intArrayOf(), shape(false))
  }
}
