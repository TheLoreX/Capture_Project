package com.loredesk.capture

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.view.View

internal data class DebugWord(val text: String, val bounds: Rect)

internal class OcrDebugOverlayView(context: Context) : View(context) {
  private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.rgb(45, 145, 86)
    style = Paint.Style.STROKE
    strokeWidth = dp(2f)
  }
  private val chosenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.rgb(45, 150, 220)
    style = Paint.Style.STROKE
    strokeWidth = dp(3f)
  }
  private val tapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.rgb(255, 170, 35)
    style = Paint.Style.STROKE
    strokeWidth = dp(2.5f)
  }
  private var words: List<DebugWord> = emptyList()
  private var selectedBounds: Rect? = null
  private var tapPoint: PointF? = null

  init {
    isClickable = false
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
  }

  fun update(words: List<DebugWord>, selectedBounds: Rect?, tapPoint: PointF?) {
    this.words = words
    this.selectedBounds = selectedBounds?.let(::Rect)
    this.tapPoint = tapPoint?.let { PointF(it.x, it.y) }
    postInvalidate()
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    for (word in words) {
      canvas.drawRect(word.bounds, boxPaint)
    }
    selectedBounds?.let { canvas.drawRect(it, chosenPaint) }
    tapPoint?.let { point ->
      val radius = dp(10f)
      canvas.drawCircle(point.x, point.y, radius, tapPaint)
      canvas.drawLine(point.x - radius - dp(4f), point.y, point.x + radius + dp(4f), point.y, tapPaint)
      canvas.drawLine(point.x, point.y - radius - dp(4f), point.x, point.y + radius + dp(4f), tapPaint)
    }
  }

  private fun dp(value: Float) = value * resources.displayMetrics.density
}
