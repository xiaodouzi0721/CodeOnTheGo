package io.github.jackwener.dsh.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * The dsh ContextMeter ring: a small arc filled with the latest request's share of the context
 * window. The upstream app draws it in Compose; this screen is plain Views, so it is drawn here
 * with the same geometry (14 dp, 2 dp stroke, round cap) and the same colours.
 */
class ContextRingView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
) : View(context, attrs) {

	private val density = resources.displayMetrics.density
	private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
		strokeWidth = 2f * density
		color = 0xFFE3E6EA.toInt()
	}
	private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
		style = Paint.Style.STROKE
		strokeWidth = 2f * density
		strokeCap = Paint.Cap.ROUND
		color = 0xFF6B7280.toInt()
	}
	private val bounds = RectF()

	/** How much of the window is used, 0 to 1. */
	var fractionOfWindow: Float = 0f
		set(value) {
			val next = value.coerceIn(0f, 1f)
			if (next == field) return
			field = next
			postInvalidateOnAnimation()
		}

	override fun onDraw(canvas: Canvas) {
		val inset = track.strokeWidth / 2f + 0.5f * density
		bounds.set(inset, inset, width - inset, height - inset)
		canvas.drawArc(bounds, 0f, 360f, false, track)
		if (fractionOfWindow > 0f) canvas.drawArc(bounds, -90f, 360f * fractionOfWindow, false, arc)
	}
}
