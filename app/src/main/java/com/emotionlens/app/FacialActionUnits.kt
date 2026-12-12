package com.emotionlens.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** A face point in pixels. z (depth) is on the same scale as x. */
data class P3(val x: Float, val y: Float, val z: Float)

/** One facial muscle movement from Paul Ekman's Facial Action Coding System (FACS). */
data class ActionUnit(val code: String, val name: String, val color: Int)

/**
 * Measures facial muscle movements, called Action Units (AUs) in FACS:
 * brows (AU1, AU2, AU4), eyelids (AU5, AU7, AU45), cheeks (AU6), nose (AU9),
 * lips (AU10, AU12, AU14, AU15, AU20, AU23, AU24, AU25), chin (AU17) and jaw (AU26).
 *
 * Each AU is measured two independent ways and the stronger reading is used:
 *  1. Geometry: distances between the 478 face points (e.g. brow height above the eye,
 *     mouth-corner height, nose-to-lip distance), measured in eye-widths so distance
 *     to the camera doesn't matter, along the face's own up/down axis so head tilt
 *     doesn't matter.
 *  2. Google MediaPipe's 52 expression scores (browInnerUp, noseSneer, ...).
 *
 * Faces differ, so every measurement is compared with the same person's relaxed
 * face. That "neutral" is learned automatically (the typical value over the last
 * ~20 seconds), or set instantly with [startCalibration].
 */
class FacialActionUnits {

    companion object {
        const val AU1 = 0
        const val AU2 = 1
        const val AU4 = 2
        const val AU5 = 3
        const val AU6 = 4
        const val AU7 = 5
        const val AU9 = 6
        const val AU10 = 7
        const val AU12 = 8
        const val AU14 = 9
        const val AU15 = 10
        const val AU17 = 11
        const val AU20 = 12
        const val AU23 = 13
        const val AU24 = 14
        const val AU25 = 15
        const val AU26 = 16
        const val AU45 = 17
        const val COUNT = 18

        private const val BROW = 0xFF64B5F6.toInt()
        private const val EYE = 0xFF4DD0E1.toInt()
        private const val CHEEK = 0xFFFFB74D.toInt()
        private const val NOSE = 0xFF81C784.toInt()
        private const val CORNER = 0xFFFFD54F.toInt()
        private const val LIPS = 0xFFF06292.toInt()
        private const val CHIN = 0xFFBA68C8.toInt()
        private const val JAW = 0xFFE57373.toInt()

        val UNITS = listOf(
            ActionUnit("AU1", "Inner brow up", BROW),
            ActionUnit("AU2", "Outer brow up", BROW),
            ActionUnit("AU4", "Brow lowered", BROW),
            ActionUnit("AU5", "Eyes widened", EYE),
            ActionUnit("AU6", "Cheeks raised", CHEEK),
            ActionUnit("AU7", "Lids tightened", EYE),
            ActionUnit("AU9", "Nose wrinkled", NOSE),
            ActionUnit("AU10", "Upper lip up", NOSE),
            ActionUnit("AU12", "Lip corners up", CORNER),
            ActionUnit("AU14", "Dimpler", CORNER),
            ActionUnit("AU15", "Lip corners down", CORNER),
            ActionUnit("AU17", "Chin raised", CHIN),
            ActionUnit("AU20", "Lips stretched", LIPS),
            ActionUnit("AU23", "Lips tightened", LIPS),
            ActionUnit("AU24", "Lips pressed", LIPS),
            ActionUnit("AU25", "Lips parted", LIPS),
            ActionUnit("AU26", "Jaw dropped", JAW),
            ActionUnit("AU45", "Blink", EYE),
        )

        // Geometric measurements (see measure()).
        private const val G_INNER_BROW = 0
        private const val G_OUTER_BROW = 1
        private const val G_BROW_GAP = 2
        private const val G_EYE_OPEN = 3
        private const val G_CHEEK = 4
        private const val G_NOSE = 5
        private const val G_UPPER_LIP = 6
        private const val G_CORNER_R = 7
        private const val G_CORNER_L = 8
        private const val G_WIDTH = 9
        private const val G_LIP_THICK = 10
        private const val G_LIP_GAP = 11
        private const val G_JAW = 12
        private const val G_CHIN = 13
        private const val G_COUNT = 14

        /** Expression scores whose resting level is learned per person. */
        private val SHAPES = arrayOf(
            "browInnerUp", "browOuterUpLeft", "browOuterUpRight", "browDownLeft", "browDownRight",
            "eyeWideLeft", "eyeWideRight", "cheekSquintLeft", "cheekSquintRight",
            "eyeSquintLeft", "eyeSquintRight", "noseSneerLeft", "noseSneerRight",
            "mouthUpperUpLeft", "mouthUpperUpRight", "mouthSmileLeft", "mouthSmileRight",
            "mouthDimpleLeft", "mouthDimpleRight", "mouthFrownLeft", "mouthFrownRight",
            "mouthShrugLower", "mouthStretchLeft", "mouthStretchRight", "mouthRollLower",
            "mouthRollUpper", "mouthPressLeft", "mouthPressRight", "jawOpen",
        )
        private val SHAPE_INDEX = SHAPES.withIndex().associate { it.value to it.index }
        private val CHANNELS = G_COUNT + SHAPES.size

        private const val SAMPLE_EVERY_MS = 200L
        private const val READY_SAMPLES = 10       // ~2 s of face before geometry is trusted
        private const val CALIBRATION_FRAMES = 15
        private const val FORGET_AFTER_MS = 5000L  // face gone this long = maybe a new person
    }

    /** Everything measured for one frame. */
    class Result(
        /** Intensity 0..1 of each AU, in the order of [UNITS]. */
        val intensity: FloatArray,
        /** How one-sided the lip-corner movement is, 0..1 (used for contempt). */
        val asymmetry: Float,
        /** True once this person's neutral face is known (geometry in use). */
        val baselineReady: Boolean,
    )

    private val baseline = Baseline(CHANNELS)
    private var lastSampleMs = Long.MIN_VALUE
    private var lastFaceMs = Long.MIN_VALUE
    private var calibrationLeft = 0
    private val smoother = Smoother(alpha = 0.4f)
    private val asymSmoother = Smoother(alpha = 0.3f)

    /** True while learning the neutral face after [startCalibration]. */
    val isCalibrating: Boolean get() = calibrationLeft > 0

    /** True when the neutral face was set by hand (it then stays fixed). */
    val isCalibrated: Boolean get() = baseline.frozen && calibrationLeft == 0

    /** Use the next few frames as this person's relaxed face. */
    fun startCalibration() {
        baseline.reset()
        baseline.frozen = true
        calibrationLeft = CALIBRATION_FRAMES
    }

    fun clearCalibration() {
        baseline.reset()
        baseline.frozen = false
        calibrationLeft = 0
    }

    /** Call when no face is visible. */
    fun onNoFace(timeMs: Long) {
        smoother.reset()
        asymSmoother.reset()
        if (lastFaceMs != Long.MIN_VALUE && timeMs - lastFaceMs > FORGET_AFTER_MS) {
            clearCalibration()
            lastFaceMs = Long.MIN_VALUE
        }
    }

    fun resetSmoothing() {
        smoother.reset()
        asymSmoother.reset()
    }

    /**
     * [shapes]: MediaPipe expression scores by name. [face]: the 478 face points (or null
     * if only the scores are available). [timeMs]: frame time.
     */
    fun update(shapes: Map<String, Float>, face: List<P3>?, timeMs: Long): Result {
        lastFaceMs = timeMs
        val geo = if (face != null && face.size >= 468) measure(face) else null

        // Current values of all channels (geometry first, then expression scores).
        val now = FloatArray(CHANNELS)
        geo?.copyInto(now, 0)
        for ((i, name) in SHAPES.withIndex()) now[G_COUNT + i] = shapes[name] ?: 0f

        // Learn the neutral face.
        if (calibrationLeft > 0) {
            baseline.add(now, hasGeometry = geo != null)
            calibrationLeft--
            if (calibrationLeft == 0) smoother.reset()
        } else if (!baseline.frozen && geo != null &&
            (lastSampleMs == Long.MIN_VALUE || timeMs - lastSampleMs >= SAMPLE_EVERY_MS)
        ) {
            baseline.add(now, hasGeometry = true)
            lastSampleMs = timeMs
        }
        val ready = baseline.count >= READY_SAMPLES || (baseline.frozen && baseline.count > 0 && calibrationLeft == 0)
        val base = baseline.median

        // ---- From expression scores (each minus this person's resting level) ----
        fun s(name: String): Float {
            val i = SHAPE_INDEX[name]
            val raw = shapes[name] ?: 0f
            if (i == null || !ready) return raw
            val rest = base[G_COUNT + i].coerceAtMost(0.7f)
            return ((raw - rest) / (1f - rest)).coerceIn(0f, 1f)
        }
        fun pair(name: String) = (s(name + "Left") + s(name + "Right")) / 2f

        val b = FloatArray(COUNT)
        b[AU1] = ramp(s("browInnerUp"), 0.05f, 0.5f)
        b[AU2] = ramp(pair("browOuterUp"), 0.05f, 0.5f)
        b[AU4] = ramp(pair("browDown"), 0.05f, 0.5f)
        b[AU5] = ramp(pair("eyeWide"), 0.05f, 0.4f)
        b[AU6] = ramp(pair("cheekSquint"), 0.05f, 0.4f)
        b[AU7] = ramp(pair("eyeSquint"), 0.08f, 0.5f)
        b[AU9] = ramp(pair("noseSneer"), 0.05f, 0.4f)
        b[AU10] = ramp(pair("mouthUpperUp"), 0.08f, 0.5f)
        val smileL = ramp(s("mouthSmileLeft"), 0.08f, 0.6f)
        val smileR = ramp(s("mouthSmileRight"), 0.08f, 0.6f)
        b[AU12] = (smileL + smileR) / 2f
        val dimpleL = ramp(s("mouthDimpleLeft"), 0.05f, 0.4f)
        val dimpleR = ramp(s("mouthDimpleRight"), 0.05f, 0.4f)
        b[AU14] = (dimpleL + dimpleR) / 2f
        b[AU15] = ramp(pair("mouthFrown"), 0.05f, 0.35f)
        b[AU17] = ramp(s("mouthShrugLower"), 0.08f, 0.5f)
        b[AU20] = ramp(pair("mouthStretch"), 0.05f, 0.4f)
        b[AU23] = ramp(max(s("mouthRollLower"), s("mouthRollUpper")), 0.05f, 0.4f)
        b[AU24] = ramp(pair("mouthPress"), 0.08f, 0.5f)
        b[AU26] = ramp(s("jawOpen"), 0.1f, 0.6f)
        b[AU25] = ramp(s("jawOpen"), 0.05f, 0.25f)
        val blink = ramp(((shapes["eyeBlinkLeft"] ?: 0f) + (shapes["eyeBlinkRight"] ?: 0f)) / 2f, 0.45f, 0.75f)
        b[AU45] = blink
        var asym = max(abs(smileL - smileR), abs(dimpleL - dimpleR))

        // ---- From face geometry (each compared with this person's neutral face) ----
        val out = b.copyOf()
        if (geo != null) {
            // Lips apart can be judged without a baseline.
            out[AU25] = max(out[AU25], ramp(geo[G_LIP_GAP], 0.10f, 0.20f))
        }
        if (geo != null && ready && baseline.allGeometry) {
            val d = FloatArray(G_COUNT) { geo[it] - base[it] }
            val g = FloatArray(COUNT)
            g[AU1] = ramp(d[G_INNER_BROW], 0.02f, 0.10f)
            g[AU2] = ramp(d[G_OUTER_BROW], 0.02f, 0.10f)
            val browsTogether = ramp(-d[G_BROW_GAP], 0.01f, 0.06f)
            val browsDown = ramp(-d[G_INNER_BROW], 0.015f, 0.06f)
            g[AU4] = 0.7f * max(browsTogether, browsDown) + 0.3f * min(browsTogether, browsDown)
            g[AU5] = ramp(d[G_EYE_OPEN], 0.03f, 0.12f)
            g[AU7] = ramp(-d[G_EYE_OPEN], 0.03f, 0.10f) * (1f - blink)
            g[AU6] = ramp(-d[G_CHEEK], 0.015f, 0.07f)
            g[AU9] = ramp(-d[G_NOSE], 0.012f, 0.05f)
            g[AU10] = ramp(-d[G_UPPER_LIP], 0.012f, 0.05f)
            val cornerR = ramp(d[G_CORNER_R], 0.015f, 0.09f)
            val cornerL = ramp(d[G_CORNER_L], 0.015f, 0.09f)
            g[AU12] = (cornerR + cornerL) / 2f
            g[AU15] = ramp(-(d[G_CORNER_R] + d[G_CORNER_L]) / 2f, 0.01f, 0.05f)
            g[AU20] = ramp(d[G_WIDTH], 0.03f, 0.15f) * (1f - max(cornerR, cornerL))
            val thinner = ramp(-d[G_LIP_THICK], 0.02f, 0.10f)
            g[AU23] = 0.7f * thinner
            g[AU24] = thinner
            g[AU25] = ramp(d[G_LIP_GAP], 0.03f, 0.10f)
            g[AU26] = ramp(d[G_JAW], 0.04f, 0.30f)
            g[AU17] = ramp(-d[G_CHIN], 0.01f, 0.05f) * (1f - g[AU26])
            for (i in 0 until COUNT) out[i] = max(out[i], g[i])
            asym = max(asym, abs(cornerL - cornerR))
        }
        out[AU7] *= (1f - blink)

        val smoothed = smoother.update(out)
        val smoothedAsym = asymSmoother.update(floatArrayOf(asym))[0]
        return Result(smoothed, smoothedAsym, ready)
    }

    /**
     * Distances between face points, in eye-widths (distance between the eye centres),
     * measured along the face's own up/down and left/right axes.
     */
    internal fun measure(p: List<P3>): FloatArray {
        fun mid(a: Int, b: Int) = P3((p[a].x + p[b].x) / 2f, (p[a].y + p[b].y) / 2f, (p[a].z + p[b].z) / 2f)
        fun sub(a: P3, b: P3) = floatArrayOf(a.x - b.x, a.y - b.y, a.z - b.z)
        fun len(v: FloatArray) = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

        val rightEye = mid(33, 133)
        val leftEye = mid(263, 362)
        val eyeAxis = sub(leftEye, rightEye)
        val iod = len(eyeAxis).coerceAtLeast(1e-3f)
        val upRaw = sub(p[10], p[152])               // forehead minus chin
        val upLen = len(upRaw).coerceAtLeast(1e-3f)
        val up = floatArrayOf(upRaw[0] / upLen, upRaw[1] / upLen, upRaw[2] / upLen)
        val right = floatArrayOf(eyeAxis[0] / iod, eyeAxis[1] / iod, eyeAxis[2] / iod)

        fun height(a: P3, b: P3) = dot(sub(a, b), up) / iod
        fun h(a: Int, b: Int) = height(p[a], p[b])
        fun dist(a: Int, b: Int) = len(sub(p[a], p[b])) / iod

        val g = FloatArray(G_COUNT)
        g[G_INNER_BROW] = (h(107, 133) + h(336, 362)) / 2f
        g[G_OUTER_BROW] = (h(46, 33) + h(276, 263)) / 2f
        g[G_BROW_GAP] = dist(55, 285)
        g[G_EYE_OPEN] = (len(sub(p[159], p[145])) / len(sub(p[33], p[133])).coerceAtLeast(1e-3f) +
            len(sub(p[386], p[374])) / len(sub(p[263], p[362])).coerceAtLeast(1e-3f)) / 2f
        g[G_CHEEK] = (h(145, 50) + h(374, 280)) / 2f
        g[G_NOSE] = height(mid(133, 362), mid(98, 327))
        g[G_UPPER_LIP] = h(2, 0)
        // Reference for the mouth corners: a third of the way from the upper to the lower lip.
        // When the jaw drops the corners move down about that much, so jaw movement alone
        // doesn't look like smiling or frowning.
        val a = p[13]
        val b = p[14]
        val lipRef = P3(a.x + 0.35f * (b.x - a.x), a.y + 0.35f * (b.y - a.y), a.z + 0.35f * (b.z - a.z))
        g[G_CORNER_R] = height(p[61], lipRef)
        g[G_CORNER_L] = height(p[291], lipRef)
        g[G_WIDTH] = dot(sub(p[291], p[61]), right) / iod
        g[G_LIP_THICK] = h(0, 13) + h(14, 17)
        g[G_LIP_GAP] = h(13, 14)
        g[G_JAW] = h(1, 152)
        g[G_CHIN] = h(17, 152)
        return g
    }

    /** Keeps the last ~20 s of samples and their median (the person's typical, relaxed face). */
    private class Baseline(private val channels: Int, private val capacity: Int = 100) {
        private val data = Array(channels) { FloatArray(capacity) }
        private var next = 0
        var count = 0
            private set
        var frozen = false
        val median = FloatArray(channels)
        private val scratch = FloatArray(capacity)
        private var withoutGeometry = 0

        /** True when every stored sample included face geometry. */
        val allGeometry: Boolean get() = withoutGeometry == 0

        fun add(values: FloatArray, hasGeometry: Boolean) {
            if (!hasGeometry) withoutGeometry++
            for (c in 0 until channels) data[c][next] = values[c]
            next = (next + 1) % capacity
            if (count < capacity) count++
            for (c in 0 until channels) {
                for (i in 0 until count) scratch[i] = data[c][i]
                scratch.sort(0, count)
                median[c] = scratch[count / 2]
            }
        }

        fun reset() {
            count = 0
            next = 0
            withoutGeometry = 0
            median.fill(0f)
        }
    }
}
