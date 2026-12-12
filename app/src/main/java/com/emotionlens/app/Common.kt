package com.emotionlens.app

import kotlin.math.exp
import kotlin.math.sqrt

/** A point in image pixels, plus how sure the model is that it is visible (0..1). */
data class Pt(val x: Float, val y: Float, val vis: Float = 1f)

/** One labelled percentage shown on screen (value is 0..1). */
data class Score(val label: String, val value: Float, val color: Int)

/** 0 when [v] is below [lo], 1 when above [hi], a straight line in between. */
internal fun ramp(v: Float, lo: Float, hi: Float): Float =
    ((v - lo) / (hi - lo)).coerceIn(0f, 1f)

internal fun dist(a: Pt, b: Pt): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    return sqrt(dx * dx + dy * dy)
}

/** Turns raw scores into percentages that add up to 100%. Higher [sharpness] = more decisive. */
internal fun softmax(scores: FloatArray, sharpness: Float): FloatArray {
    val top = scores.maxOrNull() ?: 0f
    val e = FloatArray(scores.size) { exp((scores[it] - top) * sharpness) }
    val total = e.sum()
    return FloatArray(e.size) { e[it] / total }
}

/** Smooths numbers over time so the bars don't flicker from frame to frame. */
class Smoother(private val alpha: Float) {
    private var state: FloatArray? = null

    fun update(values: FloatArray): FloatArray {
        val s = state
        val out = if (s == null || s.size != values.size) {
            values.copyOf()
        } else {
            FloatArray(values.size) { s[it] + alpha * (values[it] - s[it]) }
        }
        state = out
        return out
    }

    fun reset() {
        state = null
    }
}

/** Everything the screen needs from one analysed camera frame. */
data class AnalysisResult(
    val imageWidth: Int,
    val imageHeight: Int,
    val facePoints: List<Pt>?,
    val posePoints: List<Pt>?,
    val faceScores: List<Score>?,
    /** The strongest facial muscle movements (FACS Action Units), for the panel. */
    val muscleScores: List<Score>?,
    /** Intensity of every Action Unit, in the order of FacialActionUnits.UNITS. */
    val actionUnits: FloatArray?,
    val bodyScores: List<Score>?,
    val bodyHint: String?,
    val calibrating: Boolean,
    val calibrated: Boolean,
    val inferenceMs: Long,
    val usingGpu: Boolean,
)
