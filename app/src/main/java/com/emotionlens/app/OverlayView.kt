package com.emotionlens.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.emotionlens.app.FacialActionUnits.Companion.AU1
import com.emotionlens.app.FacialActionUnits.Companion.AU10
import com.emotionlens.app.FacialActionUnits.Companion.AU12
import com.emotionlens.app.FacialActionUnits.Companion.AU14
import com.emotionlens.app.FacialActionUnits.Companion.AU15
import com.emotionlens.app.FacialActionUnits.Companion.AU17
import com.emotionlens.app.FacialActionUnits.Companion.AU2
import com.emotionlens.app.FacialActionUnits.Companion.AU20
import com.emotionlens.app.FacialActionUnits.Companion.AU23
import com.emotionlens.app.FacialActionUnits.Companion.AU24
import com.emotionlens.app.FacialActionUnits.Companion.AU25
import com.emotionlens.app.FacialActionUnits.Companion.AU26
import com.emotionlens.app.FacialActionUnits.Companion.AU4
import com.emotionlens.app.FacialActionUnits.Companion.AU45
import com.emotionlens.app.FacialActionUnits.Companion.AU5
import com.emotionlens.app.FacialActionUnits.Companion.AU6
import com.emotionlens.app.FacialActionUnits.Companion.AU7
import com.emotionlens.app.FacialActionUnits.Companion.AU9
import kotlin.math.max

/**
 * Draws the body skeleton and the face: all 478 tracked face points, plus outlines of
 * the brows, eyes, nose, cheeks, lips, chin and jaw that light up (brighter and thicker)
 * as the muscles in that area move. The most active muscles get an "AU" tag.
 */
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
        private val JAW = intArrayOf(
            454, 323, 361, 288, 397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136, 172, 58, 132, 93, 234,
        )
        private val LIPS_OUTER = intArrayOf(
            61, 146, 91, 181, 84, 17, 314, 405, 321, 375, 291, 409, 270, 269, 267, 0, 37, 39, 40, 185,
        )
        private val LIPS_INNER = intArrayOf(
            78, 95, 88, 178, 87, 14, 317, 402, 318, 324, 308, 415, 310, 311, 312, 13, 82, 81, 80, 191,
        )
        private val LEFT_EYE = intArrayOf(263, 249, 390, 373, 374, 380, 381, 382, 362, 398, 384, 385, 386, 387, 388, 466)
        private val RIGHT_EYE = intArrayOf(33, 7, 163, 144, 145, 153, 154, 155, 133, 173, 157, 158, 159, 160, 161, 246)
        private val LEFT_BROW_UPPER = intArrayOf(300, 293, 334, 296, 336)
        private val LEFT_BROW_LOWER = intArrayOf(276, 283, 282, 295, 285)
        private val RIGHT_BROW_UPPER = intArrayOf(70, 63, 105, 66, 107)
        private val RIGHT_BROW_LOWER = intArrayOf(46, 53, 52, 65, 55)
        private val NOSE_BRIDGE = intArrayOf(168, 6, 197, 195, 5, 4, 1)
        private val NOSE_BOTTOM = intArrayOf(98, 97, 2, 326, 327)

        /** Where each muscle's tag is drawn (a face point near that muscle). */
        private val TAG_ANCHOR = intArrayOf(
            9,   // AU1 inner brow
            334, // AU2 outer brow
            9,   // AU4 brow lowerer
            263, // AU5 upper lid
            280, // AU6 cheek
            33,  // AU7 lid tightener
            197, // AU9 nose
            2,   // AU10 upper lip
            291, // AU12 lip corner
            61,  // AU14 dimpler
            291, // AU15 lip corner down
            199, // AU17 chin
            61,  // AU20 lip stretcher
            17,  // AU23 lips
            17,  // AU24 lips
            14,  // AU25 lips apart
            152, // AU26 jaw
            33,  // AU45 blink
        )
        private const val IDLE_COLOR = 0x99FFFFFF.toInt()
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
    private val meshPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x59FFFFFF
        style = Paint.Style.FILL
    }
    private val regionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val labelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF000000.toInt()
        textSize = 16f * density
        isFakeBoldText = true
    }
    private val tagText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF000000.toInt()
        textSize = 11f * density
        isFakeBoldText = true
    }
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val box = RectF()

    fun setResult(r: AnalysisResult?) {
        result = r
        invalidate()
    }

    /** Mixes [from] toward [to]; t = 0..1. */
    private fun blend(from: Int, to: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(c: Int, shift: Int) = (c shr shift) and 0xFF
        fun mix(shift: Int) = (ch(from, shift) + (ch(to, shift) - ch(from, shift)) * k).toInt()
        return (mix(24) shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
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

        val pts = r.facePoints ?: return
        if (pts.size < 468) return
        val au = r.actionUnits

        // The strongest of several muscles, and that muscle's colour.
        fun activity(vararg units: Int): Pair<Float, Int> {
            if (au == null) return 0f to IDLE_COLOR
            val top = units.maxByOrNull { au[it] } ?: return 0f to IDLE_COLOR
            return au[top] to FacialActionUnits.UNITS[top].color
        }

        // 1. Every tracked point, faintly.
        val dot = 1.1f * density
        for (p in pts) canvas.drawCircle(sx(p), sy(p), dot, meshPaint)

        // 2. Muscle regions: brighter and thicker the more they move.
        fun outline(indices: IntArray, closed: Boolean, level: Pair<Float, Int>) {
            path.reset()
            indices.forEachIndexed { k, i ->
                val p = pts[i]
                if (k == 0) path.moveTo(sx(p), sy(p)) else path.lineTo(sx(p), sy(p))
            }
            if (closed) path.close()
            regionPaint.color = blend(IDLE_COLOR, level.second, level.first * 1.5f)
            regionPaint.strokeWidth = (1.5f + 4f * level.first) * density
            canvas.drawPath(path, regionPaint)
        }
        fun ring(index: Int, level: Pair<Float, Int>) {
            val p = pts[index]
            regionPaint.color = blend(0x40FFFFFF, level.second, level.first * 1.5f)
            regionPaint.strokeWidth = (1.5f + 3f * level.first) * density
            canvas.drawCircle(sx(p), sy(p), (6f + 10f * level.first) * density, regionPaint)
        }

        outline(FACE_OVAL, true, 0f to IDLE_COLOR)
        outline(JAW, false, activity(AU26))
        val brows = activity(AU1, AU2, AU4)
        outline(LEFT_BROW_UPPER, false, brows)
        outline(LEFT_BROW_LOWER, false, brows)
        outline(RIGHT_BROW_UPPER, false, brows)
        outline(RIGHT_BROW_LOWER, false, brows)
        val eyes = activity(AU5, AU7, AU45)
        outline(LEFT_EYE, true, eyes)
        outline(RIGHT_EYE, true, eyes)
        val nose = activity(AU9)
        outline(NOSE_BRIDGE, false, nose)
        outline(NOSE_BOTTOM, false, activity(AU9, AU10))
        val cheeks = activity(AU6)
        ring(50, cheeks)
        ring(280, cheeks)
        val lips = activity(AU10, AU12, AU14, AU15, AU20, AU23, AU24, AU25)
        outline(LIPS_OUTER, true, lips)
        outline(LIPS_INNER, true, lips)
        ring(199, activity(AU17))

        // 3. Tags on the three most active muscles.
        if (au != null) {
            val pad = 4f * density
            FacialActionUnits.UNITS.indices
                .filter { au[it] > 0.3f }
                .sortedByDescending { au[it] }
                .take(3)
                .forEach { i ->
                    val unit = FacialActionUnits.UNITS[i]
                    val anchor = pts[TAG_ANCHOR[i]]
                    val text = unit.code
                    val w = tagText.measureText(text)
                    val x = sx(anchor) + 6f * density
                    val y = sy(anchor)
                    box.set(x, y - tagText.textSize, x + w + 2 * pad, y + pad)
                    labelBg.color = unit.color
                    canvas.drawRoundRect(box, 6f * density, 6f * density, labelBg)
                    canvas.drawText(text, x + pad, y, tagText)
                }
        }

        // 4. Strongest emotion, just above the head.
        val top = r.faceScores?.maxByOrNull { it.value } ?: return
        val text = "${top.label} ${(top.value * 100).toInt()}%"
        val minY = FACE_OVAL.minOf { sy(pts[it]) }
        val centerX = FACE_OVAL.map { sx(pts[it]) }.average().toFloat()
        val textWidth = labelText.measureText(text)
        val pad = 8f * density
        val boxHeight = labelText.textSize + pad
        val left = (centerX - textWidth / 2f - pad).coerceIn(0f, max(0f, width - textWidth - 2 * pad))
        val bottom = (minY - 6f * density).coerceAtLeast(boxHeight)
        box.set(left, bottom - boxHeight, left + textWidth + 2 * pad, bottom)
        labelBg.color = top.color
        canvas.drawRoundRect(box, 10f * density, 10f * density, labelBg)
        canvas.drawText(text, box.left + pad, box.bottom - pad / 2f - labelText.descent() / 2f, labelText)
    }
}
