package com.emotionlens.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult
import kotlin.math.max

/**
 * Runs on a background thread. For each camera frame it:
 *  1. turns the frame upright (and mirrors it for the selfie camera),
 *  2. runs Google MediaPipe's face model (478 face points + 52 expression scores)
 *     and pose model (33 body points),
 *  3. turns those into emotion / body-language percentages.
 */
class FrameAnalyzer(
    context: Context,
    private val onResult: (AnalysisResult) -> Unit,
    private val onError: (String) -> Unit,
) {
    companion object {
        private const val TAG = "EmotionLens"
        private const val FACE_MODEL = "face_landmarker.task"
        private const val POSE_MODEL = "pose_landmarker_full.task"
        private const val PREFS = "emotion_lens"
        private const val KEY_GPU_PENDING = "gpu_attempt_pending"
        private const val KEY_GPU_DISABLED = "gpu_disabled"
    }

    @Volatile var isFrontCamera = false

    private val appContext = context.applicationContext
    private var faceLandmarker: FaceLandmarker? = null
    private var poseLandmarker: PoseLandmarker? = null
    private var usingGpu = false
    private var gpuConfirmed = false
    private var lastTimestamp = 0L

    // Remembers if the graphics chip (GPU) crashed the app, so the next start uses the CPU.
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val faceEstimator = FaceEmotionEstimator()
    private val bodyEstimator = BodyLanguageEstimator()

    @Volatile private var calibrationRequested = false
    @Volatile private var resetRequested = false

    init {
        if (prefs.getBoolean(KEY_GPU_PENDING, false)) {
            // The last GPU start never finished: it probably crashed. Stay on the CPU from now on.
            Log.w(TAG, "Previous GPU start did not complete; using CPU")
            disableGpu()
        }
        createLandmarkers(preferGpu = !prefs.getBoolean(KEY_GPU_DISABLED, false))
    }

    private fun disableGpu() {
        prefs.edit().putBoolean(KEY_GPU_DISABLED, true).putBoolean(KEY_GPU_PENDING, false).commit()
    }

    /** Learn the current face as "neutral" (takes ~20 frames). */
    fun requestCalibration() {
        calibrationRequested = true
    }

    /** Forget motion history, e.g. after switching cameras. */
    fun requestReset() {
        resetRequested = true
    }

    private fun createLandmarkers(preferGpu: Boolean) {
        closeLandmarkers()
        if (preferGpu) {
            try {
                prefs.edit().putBoolean(KEY_GPU_PENDING, true).commit()
                build(Delegate.GPU)
                usingGpu = true
                Log.i(TAG, "Models loaded on GPU")
                return
            } catch (e: Throwable) {
                Log.w(TAG, "GPU not available, falling back to CPU", e)
                disableGpu()
                closeLandmarkers()
            }
        }
        try {
            build(Delegate.CPU)
            usingGpu = false
            Log.i(TAG, "Models loaded on CPU")
        } catch (e: Throwable) {
            Log.e(TAG, "Could not load models", e)
            onError("Could not load the AI models: ${e.message}")
        }
    }

    private fun build(delegate: Delegate) {
        val faceOptions = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(
                BaseOptions.builder().setModelAssetPath(FACE_MODEL).setDelegate(delegate).build()
            )
            .setRunningMode(RunningMode.VIDEO)
            .setNumFaces(1)
            .setMinFaceDetectionConfidence(0.5f)
            .setMinFacePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .setOutputFaceBlendshapes(true)
            .build()
        faceLandmarker = FaceLandmarker.createFromOptions(appContext, faceOptions)

        val poseOptions = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(
                BaseOptions.builder().setModelAssetPath(POSE_MODEL).setDelegate(delegate).build()
            )
            .setRunningMode(RunningMode.VIDEO)
            .setNumPoses(1)
            .setMinPoseDetectionConfidence(0.5f)
            .setMinPosePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build()
        poseLandmarker = PoseLandmarker.createFromOptions(appContext, poseOptions)
    }

    private fun closeLandmarkers() {
        try { faceLandmarker?.close() } catch (_: Throwable) {}
        try { poseLandmarker?.close() } catch (_: Throwable) {}
        faceLandmarker = null
        poseLandmarker = null
    }

    fun close() = closeLandmarkers()

    /** Called by CameraX for every frame (on the analysis thread). */
    fun analyze(image: ImageProxy) {
        val bitmap = try {
            uprightBitmap(image)
        } catch (e: Throwable) {
            Log.w(TAG, "Could not read camera frame", e)
            null
        } finally {
            image.close()
        }
        if (bitmap != null) process(bitmap)
    }

    private fun uprightBitmap(image: ImageProxy): Bitmap {
        val source = image.toBitmap()
        val rotation = image.imageInfo.rotationDegrees
        val mirror = isFrontCamera
        if (rotation == 0 && !mirror) return source
        val matrix = Matrix().apply {
            postRotate(rotation.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, false)
    }

    private fun process(bitmap: Bitmap) {
        if (resetRequested) {
            resetRequested = false
            faceEstimator.reset()
            bodyEstimator.reset()
        }
        if (calibrationRequested) {
            calibrationRequested = false
            faceEstimator.startCalibration()
        }
        val face = faceLandmarker ?: return
        val pose = poseLandmarker ?: return

        val start = SystemClock.uptimeMillis()
        val timestamp = max(start, lastTimestamp + 1)
        lastTimestamp = timestamp

        val mpImage = BitmapImageBuilder(bitmap).build()
        val results: Pair<FaceLandmarkerResult, PoseLandmarkerResult>? = try {
            Pair(face.detectForVideo(mpImage, timestamp), pose.detectForVideo(mpImage, timestamp))
        } catch (e: Throwable) {
            Log.e(TAG, "Detection failed (gpu=$usingGpu)", e)
            if (usingGpu) {
                disableGpu()
                createLandmarkers(preferGpu = false)
            } else {
                onError("Analysis failed: ${e.message}")
            }
            null
        } finally {
            mpImage.close()
        }
        if (results == null) return
        val (faceResult, poseResult) = results
        val elapsed = SystemClock.uptimeMillis() - start
        if (usingGpu && !gpuConfirmed) {
            gpuConfirmed = true
            prefs.edit().putBoolean(KEY_GPU_PENDING, false).apply()
            Log.i(TAG, "GPU confirmed working")
        }

        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()

        // Face
        val faceLandmarks = faceResult.faceLandmarks().firstOrNull()
        val facePoints = faceLandmarks?.map { Pt(it.x() * w, it.y() * h) }
        var faceScores: List<Score>? = null
        if (faceLandmarks != null) {
            val shapes = faceResult.faceBlendshapes().orElse(null)?.firstOrNull()
            if (shapes != null) {
                faceScores = faceEstimator.estimate(shapes.associate { it.categoryName() to it.score() })
            }
        } else {
            faceEstimator.reset()
        }

        // Body
        val poseLandmarks = poseResult.landmarks().firstOrNull()
        val posePoints = poseLandmarks?.map { Pt(it.x() * w, it.y() * h, it.visibility().orElse(0f)) }
        val body = if (posePoints != null) {
            bodyEstimator.estimate(posePoints, timestamp)
        } else {
            bodyEstimator.reset()
            BodyLanguageEstimator.Output(null, BodyLanguageEstimator.NO_BODY_HINT, null)
        }

        onResult(
            AnalysisResult(
                imageWidth = bitmap.width,
                imageHeight = bitmap.height,
                facePoints = facePoints,
                posePoints = posePoints,
                faceScores = faceScores,
                bodyScores = body.scores,
                bodyHint = body.hint,
                calibrating = faceEstimator.isCalibrating,
                calibrated = faceEstimator.isCalibrated,
                inferenceMs = elapsed,
                usingGpu = usingGpu,
            )
        )
    }
}
