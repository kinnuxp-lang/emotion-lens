package com.emotionlens.app

/**
 * Turns MediaPipe's 52 facial "blendshape" scores (how much each facial muscle
 * movement is happening: smile, brow raise, nose wrinkle, ...) into emotion
 * percentages.
 *
 * The mapping follows the Facial Action Coding System (FACS) used by
 * psychologists, e.g. happiness = cheek raise + lip-corner pull,
 * surprise = brows up + eyes wide + jaw drop, anger = brows down + lids
 * tightened + lips pressed.
 *
 * An optional "neutral face" calibration removes a person's resting
 * expression (some faces naturally look a little frowning or squinting).
 */
class FaceEmotionEstimator {

    companion object {
        val LABELS = listOf("Happy", "Sad", "Angry", "Surprised", "Afraid", "Disgusted", "Neutral")
        val COLORS = intArrayOf(
            0xFFFFD54F.toInt(), // happy - yellow
            0xFF64B5F6.toInt(), // sad - blue
            0xFFE57373.toInt(), // angry - red
            0xFFBA68C8.toInt(), // surprised - purple
            0xFF9575CD.toInt(), // afraid - violet
            0xFF81C784.toInt(), // disgusted - green
            0xFFB0BEC5.toInt(), // neutral - grey
        )
        private const val CALIBRATION_FRAMES = 20
        private const val SHARPNESS = 8f
    }

    private var baseline: Map<String, Float> = emptyMap()
    private var calibrationSums: MutableMap<String, Float>? = null
    private var calibrationCount = 0
    private val smoother = Smoother(alpha = 0.35f)

    val isCalibrating: Boolean get() = calibrationSums != null
    val isCalibrated: Boolean get() = baseline.isNotEmpty()

    /** Records the next ~20 frames as this person's neutral face. */
    fun startCalibration() {
        calibrationSums = HashMap()
        calibrationCount = 0
    }

    fun clearCalibration() {
        baseline = emptyMap()
        calibrationSums = null
    }

    fun reset() = smoother.reset()

    /** [blendshapes] maps blendshape name (e.g. "mouthSmileLeft") to a 0..1 score. */
    fun estimate(blendshapes: Map<String, Float>): List<Score> {
        collectCalibration(blendshapes)
        val probabilities = smoother.update(softmax(rawScores(blendshapes), SHARPNESS))
        return LABELS.mapIndexed { i, label -> Score(label, probabilities[i], COLORS[i]) }
    }

    private fun collectCalibration(b: Map<String, Float>) {
        val sums = calibrationSums ?: return
        for ((name, value) in b) sums[name] = (sums[name] ?: 0f) + value
        calibrationCount++
        if (calibrationCount >= CALIBRATION_FRAMES) {
            baseline = sums.mapValues { (it.value / calibrationCount).coerceAtMost(0.6f) }
            calibrationSums = null
            smoother.reset()
        }
    }

    /** Raw 0..1 evidence for each emotion, in the order of [LABELS]. */
    internal fun rawScores(b: Map<String, Float>): FloatArray {
        fun v(name: String): Float {
            val raw = b[name] ?: 0f
            val base = baseline[name] ?: 0f
            return ((raw - base) / (1f - base)).coerceIn(0f, 1f)
        }
        fun both(name: String) = (v(name + "Left") + v(name + "Right")) / 2f

        val smile = both("mouthSmile")          // AU12 lip corner puller
        val cheekSquint = both("cheekSquint")   // AU6 cheek raiser
        val frown = both("mouthFrown")          // AU15 lip corner depressor
        val browInnerUp = v("browInnerUp")      // AU1 inner brow raiser
        val browOuterUp = both("browOuterUp")   // AU2 outer brow raiser
        val browDown = both("browDown")         // AU4 brow lowerer
        val eyeWide = both("eyeWide")           // AU5 upper lid raiser
        val eyeSquint = both("eyeSquint")       // AU7 lid tightener
        val jawOpen = v("jawOpen")              // AU26/27 jaw drop
        val stretch = both("mouthStretch")      // AU20 lip stretcher
        val press = both("mouthPress")          // AU24 lip presser
        val sneer = both("noseSneer")           // AU9 nose wrinkler
        val upperLip = both("mouthUpperUp")     // AU10 upper lip raiser
        val chinRaise = v("mouthShrugLower")    // AU17 chin raiser

        // A real smile suppresses the "negative" emotions.
        val smiling = ramp(smile, 0.2f, 0.5f)
        val browsUp = maxOf(browInnerUp, browOuterUp)

        val happy = 0.8f * ramp(smile, 0.15f, 0.7f) + 0.2f * ramp(cheekSquint, 0.1f, 0.5f)

        val sad = (0.4f * ramp(frown, 0.05f, 0.4f) +
            0.25f * ramp(browInnerUp, 0.1f, 0.5f) * (1f - ramp(browOuterUp, 0.2f, 0.5f)) +
            0.2f * ramp(chinRaise, 0.25f, 0.6f) +
            0.15f * ramp(press, 0.3f, 0.7f)) * (1f - smiling)

        val angry = (0.5f * ramp(browDown, 0.15f, 0.6f) +
            0.2f * ramp(eyeSquint, 0.35f, 0.75f) +
            0.2f * ramp(press, 0.3f, 0.7f) +
            0.1f * ramp(sneer, 0.1f, 0.4f)) * (1f - smiling)

        // Jaw drop alone (e.g. talking) should not count as much as jaw + brows + eyes.
        val surpriseGate = 0.4f + 0.6f * ramp(maxOf(browsUp, eyeWide), 0.1f, 0.4f)
        val surprised = (0.45f * ramp(jawOpen, 0.15f, 0.6f) +
            0.35f * ramp(browsUp, 0.15f, 0.6f) +
            0.2f * ramp(eyeWide, 0.1f, 0.5f)) * surpriseGate * (1f - 0.5f * smiling)

        val afraid = (0.35f * ramp(eyeWide, 0.1f, 0.5f) +
            0.3f * ramp(stretch, 0.1f, 0.4f) +
            0.2f * ramp(browInnerUp, 0.15f, 0.5f) +
            0.15f * ramp(jawOpen, 0.1f, 0.4f)) * (1f - smiling)

        val disgusted = (0.5f * ramp(sneer, 0.1f, 0.45f) +
            0.35f * ramp(upperLip, 0.1f, 0.45f) +
            0.15f * ramp(frown, 0.1f, 0.4f)) * (1f - 0.7f * smiling)

        val strongest = maxOf(happy, sad, angry, surprised, afraid, disgusted)
        val neutral = 0.45f * (1f - strongest).coerceAtLeast(0f)

        return floatArrayOf(happy, sad, angry, surprised, afraid, disgusted, neutral)
    }
}
