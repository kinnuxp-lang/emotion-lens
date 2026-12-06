package com.emotionlens.app

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Reads body language from the 33 body points MediaPipe finds
 * (nose, ears, shoulders, elbows, wrists, fingers, hips, knees, ...).
 *
 * It measures a handful of well-known cues:
 *  - arms crossed            -> defensive / closed
 *  - hands on hips           -> confident
 *  - arms raised high        -> excited / triumphant
 *  - arms held wide          -> open / confident
 *  - hand touching face/chin -> thinking (still) or nervous (moving)
 *  - head hanging, slumped   -> sad / low energy
 *  - shoulders pulled up     -> tense
 *  - how much the arms and head move -> calm vs restless
 * and combines them into percentages for each body state.
 *
 * All distances are measured in "shoulder widths", so it works the same
 * whether the person is near or far from the camera.
 */
class BodyLanguageEstimator {

    companion object {
        val LABELS = listOf("Relaxed", "Confident", "Excited", "Thoughtful", "Nervous", "Defensive", "Sad / low")
        val COLORS = intArrayOf(
            0xFF81C784.toInt(), // relaxed - green
            0xFF4FC3F7.toInt(), // confident - light blue
            0xFFFFB74D.toInt(), // excited - orange
            0xFFBA68C8.toInt(), // thoughtful - purple
            0xFFFF8A65.toInt(), // nervous - deep orange
            0xFFE57373.toInt(), // defensive - red
            0xFF64B5F6.toInt(), // sad - blue
        )

        // MediaPipe pose landmark numbers
        const val NOSE = 0
        const val L_EAR = 7
        const val R_EAR = 8
        const val L_SHOULDER = 11
        const val R_SHOULDER = 12
        const val L_ELBOW = 13
        const val R_ELBOW = 14
        const val L_WRIST = 15
        const val R_WRIST = 16
        const val L_INDEX = 19
        const val R_INDEX = 20
        const val L_HIP = 23
        const val R_HIP = 24

        /** Points whose movement (relative to the shoulders) counts as "activity". */
        private val MOTION_POINTS = intArrayOf(NOSE, L_ELBOW, R_ELBOW, L_WRIST, R_WRIST, L_INDEX, R_INDEX)
        private const val SHARPNESS = 5f
        const val NO_BODY_HINT = "No body found. Show the shoulders and arms."
    }

    /** The individual cues, each 0..1 (energy is in shoulder-widths per second). */
    data class Features(
        val armsCrossed: Float,
        val handsOnHips: Float,
        val armsRaised: Float,
        val openArms: Float,
        val handNearFace: Float,
        val headDown: Float,
        val shouldersRaised: Float,
        val upright: Float,
        val energy: Float,
        val armsVisible: Boolean,
    )

    data class Output(val scores: List<Score>?, val hint: String?, val features: Features?)

    private class Snapshot(val timeMs: Long, val points: List<Pt>)

    private val history = ArrayDeque<Snapshot>()
    private var energy = 0f
    private val smoother = Smoother(alpha = 0.25f)

    fun reset() {
        history.clear()
        energy = 0f
        smoother.reset()
    }

    /** [points] are the 33 pose points in image pixels; [timeMs] is the frame time. */
    fun estimate(points: List<Pt>, timeMs: Long): Output {
        if (points.size < 33) return Output(null, NO_BODY_HINT, null)
        val ls = points[L_SHOULDER]
        val rs = points[R_SHOULDER]
        if (ls.vis < 0.5f || rs.vis < 0.5f) {
            history.clear()
            return Output(null, "Show the shoulders and arms to read body language.", null)
        }
        val shoulderWidth = dist(ls, rs)
        if (shoulderWidth < 1f) return Output(null, NO_BODY_HINT, null)

        updateEnergy(points, timeMs, shoulderWidth)
        val f = features(points, shoulderWidth, energy)
        val probabilities = smoother.update(softmax(stateScores(f), SHARPNESS))
        val scores = LABELS.mapIndexed { i, label -> Score(label, probabilities[i], COLORS[i]) }
        val hint = if (!f.armsVisible) "Arms not visible: reading head and shoulders only." else null
        return Output(scores, hint, f)
    }

    /** Movement of head, arms and hands relative to the shoulders, in shoulder-widths per second. */
    private fun updateEnergy(points: List<Pt>, timeMs: Long, shoulderWidth: Float) {
        val ls = points[L_SHOULDER]
        val rs = points[R_SHOULDER]
        val midX = (ls.x + rs.x) / 2f
        val midY = (ls.y + rs.y) / 2f
        // Positions relative to the shoulders, so walking or panning the camera doesn't count.
        val relative = MOTION_POINTS.map { i ->
            val p = points[i]
            Pt((p.x - midX) / shoulderWidth, (p.y - midY) / shoulderWidth, p.vis)
        }

        if (history.isNotEmpty() && timeMs - history.last().timeMs > 1000) history.clear()
        history.addLast(Snapshot(timeMs, relative))
        while (history.size > 1 && timeMs - history.first().timeMs > 1500) history.removeFirst()

        // Compare with where things were about 0.3 s ago (less sensitive to tracking jitter).
        val past = history.lastOrNull { timeMs - it.timeMs >= 300 } ?: return
        val seconds = (timeMs - past.timeMs) / 1000f
        val speeds = ArrayList<Float>()
        for (i in relative.indices) {
            val now = relative[i]
            val before = past.points[i]
            if (min(now.vis, before.vis) < 0.3f) continue
            speeds.add(dist(now, before) / seconds)
        }
        if (speeds.isEmpty()) return
        speeds.sortDescending()
        // The two fastest-moving points (usually a hand) describe the activity best.
        val speed = speeds.take(2).average().toFloat()
        energy += 0.25f * (speed - energy)
    }

    internal fun features(p: List<Pt>, s: Float, energy: Float): Features {
        val ls = p[L_SHOULDER]
        val rs = p[R_SHOULDER]
        val midX = (ls.x + rs.x) / 2f
        val midY = (ls.y + rs.y) / 2f
        val ax = ls.x - rs.x
        val ay = ls.y - rs.y
        val axisLen2 = ax * ax + ay * ay

        // Sideways position along the shoulder line: +0.5 = left shoulder, -0.5 = right shoulder.
        // Works the same for front and back camera (mirroring doesn't matter).
        fun side(q: Pt) = ((q.x - midX) * ax + (q.y - midY) * ay) / axisLen2
        // How far below the shoulder line, in shoulder widths (negative = above).
        fun below(q: Pt) = (q.y - midY) / s
        fun visWeight(q: Pt) = 0.5f + 0.5f * ramp(q.vis, 0.2f, 0.6f)

        val lw = p[L_WRIST]
        val rw = p[R_WRIST]
        val le = p[L_ELBOW]
        val re = p[R_ELBOW]
        val lh = p[L_HIP]
        val rh = p[R_HIP]
        val nose = p[NOSE]
        val armsVisible = max(lw.vis, rw.vis) > 0.3f || max(le.vis, re.vis) > 0.5f

        // --- Arms crossed: each wrist has crossed to the other side, at chest/belly height.
        fun chestBand(q: Pt): Float {
            val h = below(q)
            return ramp(h, 0.15f, 0.45f) * (1f - ramp(h, 1.6f, 2.0f))
        }
        val crossLeft = ramp(-side(lw), -0.1f, 0.2f) * chestBand(lw)
        val crossRight = ramp(side(rw), -0.1f, 0.2f) * chestBand(rw)
        val armsCrossed = if (armsVisible) {
            sqrt(crossLeft * crossRight) * min(visWeight(lw), visWeight(rw))
        } else 0f

        // --- Hands on hips: wrist next to the hip with the elbow pointing out.
        val hipsVisible = lh.vis > 0.5f && rh.vis > 0.5f
        fun akimbo(wrist: Pt, hip: Pt, elbowOutward: Float): Float {
            val near = 1f - ramp(dist(wrist, hip) / s, 0.25f, 0.55f)
            return near * ramp(elbowOutward, 0.65f, 0.9f) * visWeight(wrist)
        }
        val handsOnHips = if (hipsVisible && armsVisible) {
            val l = akimbo(lw, lh, side(le))
            val r = akimbo(rw, rh, -side(re))
            0.6f * max(l, r) + 0.4f * min(l, r)
        } else 0f

        // --- Arms raised above the head.
        fun raised(w: Pt) = ramp(-below(w), 0.6f, 1.1f) * ramp(w.vis, 0.3f, 0.7f)
        val rl = raised(lw)
        val rr = raised(rw)
        val armsRaised = 0.6f * max(rl, rr) + 0.4f * min(rl, rr)

        // --- Arms held wide, beyond the shoulders.
        fun wide(w: Pt, outward: Float) = ramp(outward, 0.7f, 1.2f) * ramp(w.vis, 0.3f, 0.7f)
        val openArms = (wide(lw, side(lw)) + wide(rw, -side(rw))) / 2f

        // --- Hand touching face / chin.
        fun handToFace(wrist: Pt, finger: Pt): Float {
            val dw = dist(wrist, nose)
            val df = if (finger.vis > 0.3f) dist(finger, nose) else Float.MAX_VALUE
            val d = min(dw, df) / s
            return (1f - ramp(d, 0.3f, 0.65f)) * ramp(max(wrist.vis, finger.vis), 0.3f, 0.7f)
        }
        val handNearFace = max(handToFace(lw, p[L_INDEX]), handToFace(rw, p[R_INDEX]))

        // --- Head hanging down / slumped forward.
        val lEar = p[L_EAR]
        val rEar = p[R_EAR]
        val earsVisible = max(lEar.vis, rEar.vis) > 0.4f
        val earY = when {
            lEar.vis > 0.4f && rEar.vis > 0.4f -> (lEar.y + rEar.y) / 2f
            lEar.vis >= rEar.vis -> lEar.y
            else -> rEar.y
        }
        val noseBelowEars = if (earsVisible) (nose.y - earY) / s else 0.05f
        val neck = (midY - nose.y) / s // how high the head sits above the shoulders
        val headDown = max(ramp(noseBelowEars, 0.12f, 0.28f), ramp(0.48f - neck, 0f, 0.2f))

        // --- Shoulders pulled up toward the ears (tension).
        val earToShoulder = if (earsVisible) (midY - earY) / s else 0.5f
        val shouldersRaised = ramp(0.42f - earToShoulder, 0f, 0.15f) * (1f - headDown)

        val upright = ramp(neck, 0.45f, 0.62f) * (1f - shouldersRaised)

        return Features(
            armsCrossed = armsCrossed,
            handsOnHips = handsOnHips,
            armsRaised = armsRaised,
            openArms = openArms,
            handNearFace = handNearFace,
            headDown = headDown,
            shouldersRaised = shouldersRaised,
            upright = upright,
            energy = energy,
            armsVisible = armsVisible,
        )
    }

    /** Raw 0..1 evidence for each body state, in the order of [LABELS]. */
    internal fun stateScores(f: Features): FloatArray {
        val calm = 1f - ramp(f.energy, 0.15f, 0.6f)
        val active = ramp(f.energy, 0.25f, 0.8f)

        val relaxed = 0.55f * calm * (1f - f.armsCrossed) * (1f - f.headDown) *
            (1f - f.handNearFace) * (1f - f.shouldersRaised) * (1f - f.armsRaised)

        val confident = (0.45f * f.handsOnHips + 0.25f * f.openArms + 0.3f * f.upright) *
            (1f - f.headDown) * (1f - 0.8f * f.armsCrossed) * (1f - 0.5f * f.shouldersRaised) *
            (0.5f + 0.5f * calm)

        val excited = 0.6f * f.armsRaised + 0.4f * active * max(f.openArms, f.armsRaised)

        val thoughtful = 0.85f * f.handNearFace * (0.5f + 0.5f * calm)

        val nervous = 0.6f * active * (1f - f.armsRaised) * (1f - 0.5f * f.openArms) +
            0.3f * f.handNearFace * (1f - calm) +
            0.25f * f.shouldersRaised

        val defensive = f.armsCrossed * (0.85f + 0.15f * f.shouldersRaised)

        val sad = f.headDown * (0.65f + 0.35f * calm) * (1f - f.armsRaised)

        return floatArrayOf(relaxed, confident, excited, thoughtful, nervous, defensive, sad)
    }
}
