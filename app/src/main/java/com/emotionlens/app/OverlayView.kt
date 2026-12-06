package com.emotionlens.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/** Draws the detected body skeleton, face outline and a label with the top face emotion. */
class OverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    companion object {
        // Body connections between MediaPipe pose points (shoulders, arms, hands, torso, legs).
        private val BONES = arrayOf(
            11 to 12, 11 to 13, 13 to 15, 15 to 17, 15 to 19, 15 to 21, 17 to 19,
            12 to 14, 14 to 16, 16 to 18, 16 to 20, 16 to 22, 18 to 20,
            11 to 23, 12 to 24, 23 to 24, 23 to 25, 24 to 26, 25 to 27, 26 to 28,
            27 to 29, 28 to 30, 29 to 31, 30 to 32, 27 to 31, 28 to 32,
        )
        private val JOINTS = intArrayOf(11, 12, 13, 14, 15, 16, 23, 24, 25, 26, 27, 28)

        // Face mesh outlines (MediaPipe face landmark numbers).
        private val FACE_OVAL = intArrayOf(
            10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400,
            377, 152, 148, 176, 149, 150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
        )
        private val LIPS = intArrayOf(
            61, 146, 91, 181, 84, 17, 314, 405, 321, 375, 291, 409, 270, 269, 267, 0, 37, 39, 40, 185,
        )
        private val LEFT_EYE = intArrayOf(263, 249, 390, 373, 374, 380, 381, 382, 362, 398, 384, 385, 386, 387, 388, 466)
        private val RIGHT_EYE = intArrayOf(33, 7, 163, 144, 145, 153, 154, 155, 133, 173, 157, 158, 159, 160, 161, 246)
        private val LEFT_BROW = intArrayOf(300, 293, 334, 296, 336)
        private val RIGHT_BROW = intArrayOf(70, 63, 105, 66, 107)
    }

    private val density = resources.displayMetrics.density
    private var result: AnalysisResult? = null

    private val bonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4FC3F7.toInt()
        strokeWidth = 4f * density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val jointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFD54F.toInt()
        strokeWidth = 2f * density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val labelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF000000.toInt()
        textSize = 16f * density
        isFakeBoldText = true
    }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun setResult(r: AnalysisResult?) {
        result = r
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = result ?: return
        if (r.imageWidth == 0 || r.imageHeight == 0) return

        // Same "fill the screen and crop" scaling the camera preview uses.
        val scale = max(width.toFloat() / r.imageWidth, height.toFloat() / r.imageHeight)
        val dx = (width - r.imageWidth * scale) / 2f
        val dy = (height - r.imageHeight * scale) / 2f
        fun sx(p: Pt) = p.x * scale + dx
        fun sy(p: Pt) = p.y * scale + dy

        r.posePoints?.let { pts ->
            for ((a, b) in BONES) {
                val pa = pts[a]
                val pb = pts[b]
                if (pa.vis < 0.5f || pb.vis < 0.5f) continue
                canvas.drawLine(sx(pa), sy(pa), sx(pb), sy(pb), bonePaint)
            }
            for (i in JOINTS) {
                val p = pts[i]
                if (p.vis >= 0.5f) canvas.drawCircle(sx(p), sy(p), 5f * density, jointPaint)
            }
        }

        r.facePoints?.let { pts ->
            if (pts.size < 468) return@let
            fun outline(indices: IntArray, closed: Boolean) {
                val path = Path()
                indices.forEachIndexed { k, i ->
                    val p = pts[i]
                    if (k == 0) path.moveTo(sx(p), sy(p)) else path.lineTo(sx(p), sy(p))
                }
                if (closed) path.close()
                canvas.drawPath(path, facePaint)
            }
            outline(FACE_OVAL, true)
            outline(LIPS, true)
            outline(LEFT_EYE, true)
            outline(RIGHT_EYE, true)
            outline(LEFT_BROW, false)
            outline(RIGHT_BROW, false)

            // Label with the strongest face emotion, just above the head.
            val top = r.faceScores?.maxByOrNull { it.value } ?: return@let
            val text = "${top.label} ${(top.value * 100).toInt()}%"
            val minY = FACE_OVAL.minOf { sy(pts[it]) }
            val centerX = FACE_OVAL.map { sx(pts[it]) }.average().toFloat()
            val textWidth = labelText.measureText(text)
            val pad = 8f * density
            val boxHeight = labelText.textSize + pad
            val left = (centerX - textWidth / 2f - pad).coerceIn(0f, max(0f, width - textWidth - 2 * pad))
            val bottom = (minY - 6f * density).coerceAtLeast(boxHeight)
            val box = RectF(left, bottom - boxHeight, left + textWidth + 2 * pad, bottom)
            labelBg.color = top.color
            canvas.drawRoundRect(box, 10f * density, 10f * density, labelBg)
            canvas.drawText(text, box.left + pad, box.bottom - pad / 2f - labelText.descent() / 2f, labelText)
        }
    }
}
