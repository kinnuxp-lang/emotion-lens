package com.emotionlens.app

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class EstimatorTest {

    // ---------------------------------------------------------------- face

    private fun faceTop(shapes: Map<String, Float>): String {
        val est = FaceEmotionEstimator()
        var scores: List<Score> = emptyList()
        repeat(15) { scores = est.estimate(shapes) }
        return scores.maxByOrNull { it.value }!!.label
    }

    private fun both(name: String, v: Float) = mapOf(name + "Left" to v, name + "Right" to v)

    @Test fun restingFaceIsNeutral() =
        assertEquals("Neutral", faceTop(both("browDown", 0.08f) + both("eyeSquint", 0.25f)))

    @Test fun smileIsHappy() =
        assertEquals("Happy", faceTop(both("mouthSmile", 0.7f) + both("cheekSquint", 0.4f)))

    @Test fun frownIsSad() =
        assertEquals("Sad", faceTop(both("mouthFrown", 0.5f) + mapOf("browInnerUp" to 0.5f, "mouthShrugLower" to 0.6f)))

    @Test fun browsDownIsAngry() =
        assertEquals("Angry", faceTop(both("browDown", 0.7f) + both("mouthPress", 0.6f) + both("eyeSquint", 0.7f)))

    @Test fun openMouthAndRaisedBrowsIsSurprised() =
        assertEquals("Surprised", faceTop(mapOf("jawOpen" to 0.7f, "browInnerUp" to 0.7f) + both("browOuterUp", 0.7f) + both("eyeWide", 0.5f)))

    @Test fun wrinkledNoseIsDisgusted() =
        assertEquals("Disgusted", faceTop(both("noseSneer", 0.6f) + both("mouthUpperUp", 0.5f)))

    @Test fun calibrationRemovesRestingFrown() {
        val grumpyRest = both("browDown", 0.55f) + both("mouthPress", 0.5f)
        val est = FaceEmotionEstimator()
        est.startCalibration()
        repeat(25) { est.estimate(grumpyRest) }
        var scores: List<Score> = emptyList()
        repeat(15) { scores = est.estimate(grumpyRest) }
        assertEquals("Neutral", scores.maxByOrNull { it.value }!!.label)
    }

    // ---------------------------------------------------------------- body

    /** A person standing straight, arms hanging, facing the camera. Shoulder width = 100 px. */
    private fun standing(): MutableList<Pt> {
        val p = MutableList(33) { Pt(500f, 500f, 0.9f) }
        p[0] = Pt(500f, 340f, 0.99f)              // nose
        p[1] = Pt(510f, 328f); p[2] = Pt(515f, 328f); p[3] = Pt(520f, 328f)
        p[4] = Pt(490f, 328f); p[5] = Pt(485f, 328f); p[6] = Pt(480f, 328f)
        p[7] = Pt(535f, 333f); p[8] = Pt(465f, 333f)  // ears
        p[9] = Pt(508f, 356f); p[10] = Pt(492f, 356f) // mouth
        p[11] = Pt(550f, 400f, 0.99f); p[12] = Pt(450f, 400f, 0.99f) // shoulders
        p[13] = Pt(560f, 520f); p[14] = Pt(440f, 520f) // elbows
        p[15] = Pt(565f, 630f); p[16] = Pt(435f, 630f) // wrists
        p[17] = Pt(568f, 655f); p[18] = Pt(432f, 655f)
        p[19] = Pt(565f, 662f); p[20] = Pt(435f, 662f) // index fingers
        p[21] = Pt(558f, 650f); p[22] = Pt(442f, 650f)
        p[23] = Pt(535f, 650f); p[24] = Pt(465f, 650f) // hips
        p[25] = Pt(535f, 820f); p[26] = Pt(465f, 820f)
        p[27] = Pt(535f, 980f); p[28] = Pt(465f, 980f)
        return p
    }

    private fun bodyTop(pose: (Long) -> List<Pt>, frames: Int = 45): String {
        val est = BodyLanguageEstimator()
        var out: BodyLanguageEstimator.Output? = null
        for (i in 0 until frames) {
            val t = 1000L + i * 33L
            out = est.estimate(pose(t), t)
        }
        return out!!.scores!!.maxByOrNull { it.value }!!.label
    }

    @Test fun standingStillIsRelaxed() = assertEquals("Relaxed", bodyTop({ standing() }))

    @Test fun crossedArmsIsDefensive() = assertEquals("Defensive", bodyTop({
        standing().apply {
            this[13] = Pt(570f, 510f); this[14] = Pt(430f, 510f)
            this[15] = Pt(420f, 500f, 0.6f); this[16] = Pt(580f, 500f, 0.6f)
            this[19] = Pt(405f, 495f, 0.4f); this[20] = Pt(595f, 495f, 0.4f)
        }
    }))

    @Test fun handOnChinIsThoughtful() = assertEquals("Thoughtful", bodyTop({
        standing().apply {
            this[14] = Pt(450f, 520f)
            this[16] = Pt(490f, 385f); this[20] = Pt(495f, 368f)
        }
    }))

    @Test fun armsUpIsExcited() = assertEquals("Excited", bodyTop({
        standing().apply {
            this[13] = Pt(590f, 300f); this[14] = Pt(410f, 300f)
            this[15] = Pt(600f, 220f); this[16] = Pt(400f, 220f)
            this[19] = Pt(602f, 200f); this[20] = Pt(398f, 200f)
        }
    }))

    @Test fun headHangingIsSad() = assertEquals("Sad / low", bodyTop({
        standing().apply { this[0] = Pt(500f, 362f, 0.99f) }
    }))

    @Test fun handsOnHipsIsConfident() = assertEquals("Confident", bodyTop({
        standing().apply {
            this[13] = Pt(600f, 540f); this[14] = Pt(400f, 540f)
            this[15] = Pt(540f, 640f); this[16] = Pt(460f, 640f)
            this[19] = Pt(530f, 655f); this[20] = Pt(470f, 655f)
        }
    }))

    @Test fun fidgetingHandIsNervous() = assertEquals("Nervous", bodyTop({ t ->
        val dx = 15f * sin(2.0 * PI * 2.0 * t / 1000.0).toFloat() // hand shaking ~2x per second
        standing().apply {
            this[15] = Pt(565f + dx, 600f); this[19] = Pt(565f + dx, 630f)
        }
    }, frames = 60))

    @Test fun noShouldersGivesHint() {
        val est = BodyLanguageEstimator()
        val pose = standing().apply { this[11] = Pt(550f, 400f, 0.1f) }
        val out = est.estimate(pose, 1000L)
        assertEquals(null, out.scores)
    }
}
