package com.emotionlens.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.view.View

/** A titled list of labelled percentage bars, e.g. "FACE: Happy 72%, Sad 3%, ...". */
class ScoreBarsView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    /** Number of rows the panel makes room for. */
    var rows: Int = 8
        set(value) {
            field = value
            requestLayout()
        }

    /** Share of the width used for the labels. */
    var labelFraction: Float = 0.40f
        set(value) {
            field = value
            invalidate()
        }

    var title: String = ""
        set(value) {
            field = value
            invalidate()
        }

    private var scores: List<Score> = emptyList()
    private var message: String? = null

    private val density = resources.displayMetrics.density
    private val titleHeight = 24f * density
    private val rowHeight = 21f * density

    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textSize = 13f * density
        isFakeBoldText = true
        letterSpacing = 0.08f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE0E0E0.toInt()
        textSize = 12f * density
    }
    private val labelBoldPaint = Paint(labelPaint).apply {
        color = 0xFFFFFFFF.toInt()
        isFakeBoldText = true
    }
    private val percentPaint = Paint(labelPaint).apply { textAlign = Paint.Align.RIGHT }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val messagePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFBDBDBD.toInt()
        textSize = 12f * density
    }
    private val rect = RectF()

    /** Show [newScores], or [newMessage] when there is nothing to score. */
    fun setScores(newScores: List<Score>?, newMessage: String?) {
        scores = newScores ?: emptyList()
        message = newMessage
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = (titleHeight + rows * rowHeight + 4f * density).toInt()
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            resolveSize(desired, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawText(title, 0f, titleHeight - 8f * density, titlePaint)

        if (scores.isEmpty()) {
            val text = message ?: return
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, messagePaint, width.coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .build()
            canvas.save()
            canvas.translate(0f, titleHeight + 4f * density)
            layout.draw(canvas)
            canvas.restore()
            return
        }

        val best = scores.maxByOrNull { it.value }
        val labelWidth = width * labelFraction
        val percentWidth = 36f * density
        val barLeft = labelWidth
        val barRight = width - percentWidth - 4f * density
        val barHeight = 8f * density
        val radius = barHeight / 2f

        scores.forEachIndexed { i, s ->
            val top = titleHeight + i * rowHeight
            val baseline = top + rowHeight / 2f + labelPaint.textSize / 3f
            val isBest = s === best
            val paint = if (isBest) labelBoldPaint else labelPaint
            val room = labelWidth - 4f * density
            val textWidth = paint.measureText(s.label)
            if (textWidth > room && textWidth > 0f) {
                // Squeeze long labels so they never run into the bar.
                canvas.save()
                canvas.scale(room / textWidth, 1f, 0f, baseline)
                canvas.drawText(s.label, 0f, baseline, paint)
                canvas.restore()
            } else {
                canvas.drawText(s.label, 0f, baseline, paint)
            }

            val barTop = top + (rowHeight - barHeight) / 2f
            rect.set(barLeft, barTop, barRight, barTop + barHeight)
            canvas.drawRoundRect(rect, radius, radius, trackPaint)
            val fill = barLeft + (barRight - barLeft) * s.value.coerceIn(0f, 1f)
            if (fill > barLeft + 1f) {
                rect.set(barLeft, barTop, fill, barTop + barHeight)
                barPaint.color = s.color
                barPaint.alpha = if (isBest) 255 else 190
                canvas.drawRoundRect(rect, radius, radius, barPaint)
            }
            canvas.drawText("${(s.value * 100).toInt()}%", width.toFloat(), baseline, percentPaint)
        }
    }
}
