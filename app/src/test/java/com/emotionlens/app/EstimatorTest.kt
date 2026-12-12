package com.emotionlens.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class EstimatorTest {

    // ---------------------------------------------------------------- face

    /** Expression scores only (no face geometry). */
    private fun faceTop(shapes: Map<String, Float>): String {
        val est = FaceEmotionEstimator()
        var a: FaceEmotionEstimator.Analysis? = null
        for (i in 0 until 15) a = est.estimate(shapes, null, 1000L + i * 33L)
        return a!!.emotions.maxByOrNull { it.value }!!.label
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

    @Test fun oneSidedSmileIsContempt() =
        assertEquals("Contempt", faceTop(mapOf("mouthSmileLeft" to 0.65f, "mouthDimpleLeft" to 0.4f)))

    @Test fun calibrationRemovesRestingFrown() {
        val grumpyRest = both("browDown", 0.55f) + both("mouthPress", 0.5f)
        val est = FaceEmotionEstimator()
        est.startCalibration()
        var t = 1000L
        repeat(25) { est.estimate(grumpyRest, canonFace(), t); t += 33 }
        var a: FaceEmotionEstimator.Analysis? = null
        repeat(15) { a = est.estimate(grumpyRest, canonFace(), t); t += 33 }
        assertEquals("Neutral", a!!.emotions.maxByOrNull { it.value }!!.label)
    }

    // ------------------------------------------- face muscles from geometry
    // Google's canonical (reference) face; units are cm, y points up.

    private val IOD = 6.3023f // distance between the eye centres

    private val CANON = mapOf(
        0 to P3(0.0000f, -3.4064f, 5.9795f),
        1 to P3(0.0000f, -1.1269f, 7.4756f),
        2 to P3(0.0000f, -2.0890f, 6.0583f),
        10 to P3(0.0000f, 8.2618f, 4.4815f),
        13 to P3(0.0000f, -3.9944f, 5.2195f),
        14 to P3(0.0000f, -4.5424f, 5.4048f),
        17 to P3(0.0000f, -5.3651f, 5.5354f),
        33 to P3(-4.4459f, 2.6640f, 3.1734f),
        46 to P3(-5.2533f, 3.8816f, 3.3632f),
        50 to P3(-4.7655f, -0.7016f, 3.5346f),
        55 to P3(-1.2209f, 4.1422f, 5.1060f),
        61 to P3(-2.4562f, -4.3426f, 4.2839f),
        98 to P3(-1.4056f, -1.7142f, 5.2411f),
        107 to P3(-1.3956f, 5.0120f, 5.3160f),
        133 to P3(-1.8564f, 2.5852f, 3.7579f),
        145 to P3(-3.1772f, 2.2943f, 3.7757f),
        152 to P3(0.0000f, -9.4034f, 4.2645f),
        159 to P3(-3.1772f, 2.9641f, 3.8770f),
        263 to P3(4.4459f, 2.6640f, 3.1734f),
        276 to P3(5.2533f, 3.8816f, 3.3632f),
        280 to P3(4.7655f, -0.7016f, 3.5346f),
        285 to P3(1.2209f, 4.1422f, 5.1060f),
        291 to P3(2.4562f, -4.3426f, 4.2839f),
        327 to P3(1.4056f, -1.7142f, 5.2411f),
        336 to P3(1.3956f, 5.0120f, 5.3160f),
        362 to P3(1.8564f, 2.5852f, 3.7579f),
        374 to P3(3.1772f, 2.2943f, 3.7757f),
        386 to P3(3.1772f, 2.9641f, 3.8770f),
    )

    private fun canonFace(): MutableList<P3> {
        val face = MutableList(478) { P3(0f, 0f, 0f) }
        for ((i, p) in CANON) face[i] = p
        return face
    }

    /** Moves points by fractions of the eye distance (dx: toward the person's left, dy: up). */
    private fun MutableList<P3>.move(vararg idx: Int, dx: Float = 0f, dy: Float = 0f) {
        for (i in idx) {
            val p = this[i]
            this[i] = P3(p.x + dx * IOD, p.y + dy * IOD, p.z)
        }
    }

    /** 3 s of relaxed face (to learn neutral), then the expression. Returns top emotion + muscles. */
    private fun express(expression: MutableList<P3>.() -> Unit): Pair<String, FloatArray> {
        val est = FaceEmotionEstimator()
        var t = 1000L
        repeat(90) { est.estimate(emptyMap(), canonFace(), t); t += 33 }
        var a: FaceEmotionEstimator.Analysis? = null
        repeat(12) { a = est.estimate(emptyMap(), canonFace().apply(expression), t); t += 33 }
        return a!!.emotions.maxByOrNull { it.value }!!.label to a!!.actionUnits
    }

    private fun au(units: FloatArray, index: Int) = units[index]

    @Test fun relaxedFaceHasNoMuscleMovement() {
        val (top, units) = express { }
        assertEquals("Neutral", top)
        assertTrue("all muscles near zero", units.all { it < 0.1f })
    }

    @Test fun browsUpEyesWideJawDropIsSurprise() {
        val (top, u) = express {
            move(107, 336, 46, 276, 55, 285, dy = 0.12f)
            move(159, 386, dy = 0.03f); move(145, 374, dy = -0.01f)
            move(14, 17, 152, dy = -0.30f); move(61, 291, dy = -0.105f) // corners follow the jaw a little
        }
        assertEquals("Surprised", top)
        assertTrue(au(u, FacialActionUnits.AU1) > 0.6f && au(u, FacialActionUnits.AU2) > 0.6f)
        assertTrue(au(u, FacialActionUnits.AU26) > 0.6f)
    }

    @Test fun lipCornersUpAndCheeksRaisedIsHappiness() {
        val (top, u) = express {
            move(61, dx = -0.1f, dy = 0.1f); move(291, dx = 0.1f, dy = 0.1f)
            move(50, 280, dy = 0.05f)
        }
        assertEquals("Happy", top)
        assertTrue(au(u, FacialActionUnits.AU12) > 0.8f && au(u, FacialActionUnits.AU6) > 0.4f)
    }

    @Test fun browsDownTogetherLipsPressedIsAnger() {
        val (top, u) = express {
            move(107, 336, 46, 276, dy = -0.06f)
            move(55, dx = 0.04f, dy = -0.06f); move(285, dx = -0.04f, dy = -0.06f)
            move(0, dy = -0.04f); move(17, dy = 0.04f)
        }
        assertEquals("Angry", top)
        assertTrue(au(u, FacialActionUnits.AU4) > 0.8f && au(u, FacialActionUnits.AU24) > 0.5f)
    }

    @Test fun innerBrowsUpCornersDownIsSadness() {
        val (top, u) = express {
            move(107, 336, dy = 0.08f)
            move(55, dx = 0.03f); move(285, dx = -0.03f)
            move(61, 291, dy = -0.05f)
        }
        assertEquals("Sad", top)
        assertTrue(au(u, FacialActionUnits.AU1) > 0.5f && au(u, FacialActionUnits.AU15) > 0.8f)
    }

    @Test fun noseWrinkledUpperLipUpIsDisgust() {
        val (top, u) = express {
            move(98, 327, dy = 0.05f)
            move(0, dy = 0.04f)
        }
        assertEquals("Disgusted", top)
        assertTrue(au(u, FacialActionUnits.AU9) > 0.8f && au(u, FacialActionUnits.AU10) > 0.5f)
    }

    @Test fun browsUpTogetherEyesWideLipsStretchedIsFear() {
        val (top, u) = express {
            move(107, 336, dy = 0.08f); move(46, 276, dy = 0.06f)
            move(55, dx = 0.03f, dy = 0.04f); move(285, dx = -0.03f, dy = 0.04f)
            move(159, 386, dy = 0.04f)
            move(61, dx = -0.12f, dy = -0.028f); move(291, dx = 0.12f, dy = -0.028f)
            move(14, 17, 152, dy = -0.08f)
        }
        assertEquals("Afraid", top)
        assertTrue(au(u, FacialActionUnits.AU20) > 0.8f && au(u, FacialActionUnits.AU5) > 0.5f)
    }

    @Test fun oneLipCornerUpIsContempt() {
        val (top, _) = express { move(61, dy = 0.1f) }
        assertEquals("Contempt", top)
    }

    @Test fun headFurtherAwayGivesSameMuscles() {
        // Same surprise expression at half the size (person twice as far away).
        val est = FaceEmotionEstimator()
        fun scaled(face: List<P3>) = face.map { P3(it.x * 0.5f, it.y * 0.5f, it.z * 0.5f) }
        var t = 1000L
        repeat(90) { est.estimate(emptyMap(), scaled(canonFace()), t); t += 33 }
        var a: FaceEmotionEstimator.Analysis? = null
        repeat(12) {
            a = est.estimate(emptyMap(), scaled(canonFace().apply {
                move(107, 336, 46, 276, 55, 285, dy = 0.12f); move(14, 17, 152, dy = -0.30f)
                move(61, 291, dy = -0.105f)
            }), t); t += 33
        }
        assertEquals("Surprised", a!!.emotions.maxByOrNull { it.value }!!.label)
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
