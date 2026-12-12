package com.emotionlens.app

import com.emotionlens.app.FacialActionUnits.Companion.AU1
import com.emotionlens.app.FacialActionUnits.Companion.AU10
import com.emotionlens.app.FacialActionUnits.Companion.AU12
import com.emotionlens.app.FacialActionUnits.Companion.AU15
import com.emotionlens.app.FacialActionUnits.Companion.AU17
import com.emotionlens.app.FacialActionUnits.Companion.AU2
import com.emotionlens.app.FacialActionUnits.Companion.AU20
import com.emotionlens.app.FacialActionUnits.Companion.AU23
import com.emotionlens.app.FacialActionUnits.Companion.AU24
import com.emotionlens.app.FacialActionUnits.Companion.AU25
import com.emotionlens.app.FacialActionUnits.Companion.AU26
import com.emotionlens.app.FacialActionUnits.Companion.AU4
import com.emotionlens.app.FacialActionUnits.Companion.AU5
import com.emotionlens.app.FacialActionUnits.Companion.AU6
import com.emotionlens.app.FacialActionUnits.Companion.AU7
import com.emotionlens.app.FacialActionUnits.Companion.AU9
import kotlin.math.max
import kotlin.math.min

/**
 * Paul Ekman's seven basic emotions (plus neutral), built from facial muscle
 * movements (FACS Action Units) the way EMFACS describes them:
 *
 *  Happiness  AU6 + AU12            cheeks raised, lip corners pulled up
 *  Sadness    AU1 + AU4 + AU15      inner brows up and together, lip corners down
 *  Surprise   AU1 + AU2 + AU5 + AU26  brows up, eyes wide, jaw dropped
 *  Fear       AU1 + AU2 + AU4 + AU5 + AU20  brows up and together, eyes wide, lips stretched
 *  Anger      AU4 + AU5/AU7 + AU23/AU24  brows down and together, glaring, lips pressed
 *  Disgust    AU9 + AU10 (+AU15, AU17)  nose wrinkled, upper lip raised
 *  Contempt   one-sided AU12/AU14      a lip corner raised on one side only
 */
class FaceEmotionEstimator {

    companion object {
        val LABELS = listOf("Happy", "Sad", "Angry", "Afraid", "Surprised", "Disgusted", "Contempt", "Neutral")
        val COLORS = intArrayOf(
            0xFFFFD54F.toInt(), // happy - yellow
            0xFF64B5F6.toInt(), // sad - blue
            0xFFE57373.toInt(), // angry - red
            0xFF9575CD.toInt(), // afraid - violet
            0xFFBA68C8.toInt(), // surprised - purple
            0xFF81C784.toInt(), // disgusted - green
            0xFFFF8A65.toInt(), // contempt - orange
            0xFFB0BEC5.toInt(), // neutral - grey
        )
        private const val SHARPNESS = 7f
        /** How many muscle rows to show. */
        const val MUSCLE_ROWS = 8
    }

    /** Emotions, the strongest muscle movements, and all muscle intensities. */
    class Analysis(val emotions: List<Score>, val muscles: List<Score>, val actionUnits: FloatArray)

    private val units = FacialActionUnits()
    private val smoother = Smoother(alpha = 0.35f)

    val isCalibrating: Boolean get() = units.isCalibrating
    val isCalibrated: Boolean get() = units.isCalibrated

    /** Learns the current face as "neutral". */
    fun startCalibration() = units.startCalibration()

    fun clearCalibration() = units.clearCalibration()

    fun reset() {
        smoother.reset()
        units.resetSmoothing()
    }

    fun onNoFace(timeMs: Long) {
        smoother.reset()
        units.onNoFace(timeMs)
    }

    /** [shapes]: MediaPipe expression scores by name; [face]: the 478 face points, if available. */
    fun estimate(shapes: Map<String, Float>, face: List<P3>?, timeMs: Long): Analysis {
        val au = units.update(shapes, face, timeMs)
        val probabilities = smoother.update(softmax(rawScores(au.intensity, au.asymmetry), SHARPNESS))
        val emotions = LABELS.mapIndexed { i, label -> Score(label, probabilities[i], COLORS[i]) }
        val muscles = FacialActionUnits.UNITS.indices
            .sortedByDescending { au.intensity[it] }
            .take(MUSCLE_ROWS)
            .map { i ->
                val unit = FacialActionUnits.UNITS[i]
                Score("${unit.code} ${unit.name}", au.intensity[i], unit.color)
            }
        return Analysis(emotions, muscles, au.intensity)
    }

    /** Raw 0..1 evidence for each emotion, in the order of [LABELS]. */
    internal fun rawScores(a: FloatArray, asymmetry: Float): FloatArray {
        val smile = a[AU12]
        val notSmiling = 1f - smile
        val browsUp = max(a[AU1], a[AU2])

        val happy = smile * (0.8f + 0.2f * a[AU6])

        val sad = (0.4f * a[AU15] +
            0.3f * a[AU1] * (1f - 0.7f * a[AU2]) +
            0.2f * a[AU4] +
            0.1f * a[AU17]) * notSmiling

        val surprised = (0.3f * a[AU1] + 0.3f * a[AU2] + 0.15f * a[AU5] +
            0.25f * max(a[AU26], 0.6f * a[AU25])) *
            (0.3f + 0.7f * ramp(browsUp, 0.1f, 0.4f)) * (1f - 0.7f * a[AU4]) * (1f - 0.5f * smile)

        val afraid = (0.25f * a[AU1] + 0.2f * a[AU4] + 0.25f * a[AU5] + 0.3f * a[AU20]) *
            (0.3f + 0.7f * max(a[AU5], a[AU20])) * notSmiling

        val angry = (0.45f * a[AU4] + 0.15f * a[AU5] + 0.15f * a[AU7] + 0.25f * max(a[AU23], a[AU24])) *
            (0.3f + 0.7f * a[AU4]) * (1f - 0.6f * a[AU1]) * notSmiling

        val disgusted = (0.45f * a[AU9] + 0.35f * a[AU10] + 0.1f * a[AU15] + 0.1f * a[AU17]) *
            (0.3f + 0.7f * max(a[AU9], a[AU10])) * (1f - 0.8f * smile)

        // One-sided smile; a full, even smile is happiness instead.
        val contempt = ramp(asymmetry, 0.15f, 0.5f) * (1f - 0.6f * min(1f, smile * 1.5f - asymmetry).coerceAtLeast(0f))

        val strongest = maxOf(happy, sad, angry, afraid, surprised, disgusted, contempt)
        val neutral = 0.42f * (1f - strongest).coerceAtLeast(0f)

        return floatArrayOf(happy, sad, angry, afraid, surprised, disgusted, contempt, neutral)
    }
}
