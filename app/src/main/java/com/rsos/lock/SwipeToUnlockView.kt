package com.rsos.lock

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat

class SwipeToUnlockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var onUnlockListener: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val insetPx = 5f * density

    private fun spToPx(sp: Float): Float {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.surface_card)
        style = Paint.Style.FILL
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.border_subtle)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.cyan_primary)
        alpha = 110
        style = Paint.Style.FILL
    }

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.cyan_accent)
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = spToPx(14f)
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }

    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.oled_bg)
        textSize = spToPx(18f)
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    private val trackRect = RectF()
    private val fillRect = RectF()
    private val thumbRect = RectF()

    private var thumbX = insetPx
    private var isDragging = false
    private var thumbRadius = 0f
    private var maxTravel = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        trackRect.set(insetPx, insetPx, w.toFloat() - insetPx, h.toFloat() - insetPx)
        thumbRadius = ((h.toFloat() - insetPx * 2f) / 2f).coerceAtLeast(0f)
        maxTravel = (w.toFloat() - insetPx * 2f - thumbRadius * 2f).coerceAtLeast(0f)
        if (!isDragging) {
            thumbX = insetPx
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cornerRadius = trackRect.height() / 2f

        canvas.drawRoundRect(trackRect, cornerRadius, cornerRadius, trackPaint)
        canvas.drawRoundRect(trackRect, cornerRadius, cornerRadius, strokePaint)

        val progress = if (maxTravel > 0f) ((thumbX - insetPx) / maxTravel).coerceIn(0f, 1f) else 0f
        if (progress > 0.01f) {
            fillRect.set(trackRect.left, trackRect.top, thumbX + thumbRadius * 2f, trackRect.bottom)
            canvas.drawRoundRect(fillRect, cornerRadius, cornerRadius, fillPaint)
        }

        textPaint.alpha = ((1f - progress * 0.8f) * 255).toInt().coerceIn(40, 255)
        val textY = trackRect.centerY() - ((textPaint.descent() + textPaint.ascent()) / 2f)
        canvas.drawText(context.getString(R.string.swipe_to_unlock), trackRect.centerX(), textY, textPaint)

        thumbRect.set(thumbX, trackRect.top, thumbX + thumbRadius * 2f, trackRect.bottom)
        canvas.drawRoundRect(thumbRect, cornerRadius, cornerRadius, thumbPaint)

        val arrowY = thumbRect.centerY() - ((arrowPaint.descent() + arrowPaint.ascent()) / 2f)
        canvas.drawText("→", thumbRect.centerX(), arrowY, arrowPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (maxTravel <= 0f) return super.onTouchEvent(event)

        val minX = insetPx
        val maxX = insetPx + maxTravel

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hitSlop = 18f * density
                if (event.x >= thumbX - hitSlop && event.x <= thumbX + thumbRadius * 2f + hitSlop) {
                    isDragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    thumbX = (event.x - thumbRadius).coerceIn(minX, maxX)
                    invalidate()

                    val progress = (thumbX - minX) / maxTravel
                    if (progress >= UNLOCK_THRESHOLD) {
                        isDragging = false
                        resetImmediate()
                        onUnlockListener?.invoke()
                    }
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    isDragging = false
                    val progress = (thumbX - minX) / maxTravel
                    if (progress >= UNLOCK_THRESHOLD) {
                        resetImmediate()
                        onUnlockListener?.invoke()
                    } else {
                        animateThumbToStart()
                    }
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    fun resetImmediate() {
        isDragging = false
        thumbX = insetPx
        invalidate()
    }

    private fun animateThumbToStart() {
        val start = thumbX
        ValueAnimator.ofFloat(start, insetPx).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                thumbX = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    companion object {
        private const val UNLOCK_THRESHOLD = 0.85f
    }
}
