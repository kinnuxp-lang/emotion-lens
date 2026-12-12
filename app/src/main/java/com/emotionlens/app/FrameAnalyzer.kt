package com.emotionlens.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import kotlin.math.max

/**
 * Runs on a background thread. For each camera frame it:
 *  1. turns the frame upright (and mirrors it for the selfie camera),
 *  2. runs Google MediaPipe's face model (478 face points + 52 expression scores)
 *     and pose model (33 body points),
 *  3. turns those into emotion / body-language percentages.
 *
 * The models run on the phone's main processor (CPU), which works on every phone.
 * If one model fails to load, the other one keeps working.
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
        /** Frames at the start whose steps are noted for the crash report. */
        private const val TRACED_FRAMES = 5
    }

    @Volatile var isFrontCamera = false

    private val appContext = context.applicationContext
    private var faceLandmarker: FaceLandmarker? = null
    private var poseLandmarker: PoseLandmarker? = null
    private var lastTimestamp = 0L
    private var frameCount = 0
    private var reportedError = false

    private val faceEstimator = FaceEmotionEstimator()
    private val bodyEstimator = BodyLanguageEstimator()

    @Volatile private var calibrationRequested = false
    @Volatile private var resetRequested = false

    init {
        faceLandmarker = loadFace()
        poseLandmarker = loadPose()
        if (faceLandmarker == null && poseLandmarker == null) {
            onError("Could not load the AI models.")
        }
        CrashReporter.setStage(appContext, "Models loaded, waiting for camera frames")
    }

    /** Learn the current face as "neutral" (takes ~20 frames). */
    fun requestCalibration() {
        calibrationRequested = true
    }

    /** Forget motion history, e.g. after switching cameras. */
    fun requestReset() {
        resetRequested = true
    }

    private fun loadFace(): FaceLandmarker? = try {
        CrashReporter.setStage(appContext, "Loading face model")
        val options = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(
                BaseOptions.builder().setModelAssetPath(FACE_MODEL).setDelegate(Delegate.CPU).build()
            )
            .setRunningMode(RunningMode.VIDEO)
            .setNumFaces(1)
            .setMinFaceDetectionConfidence(0.5f)
            .setMinFacePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .setOutputFaceBlendshapes(true)
            .build()
        FaceLandmarker.createFromOptions(appContext, options).also { Log.i(TAG, "Face model loaded") }
    } catch (e: Throwable) {
        Log.e(TAG, "Could not load face model", e)
        onError("Face model failed to load: ${e.message}")
        null
    }

    private fun loadPose(): PoseLandmarker? = try {
        CrashReporter.setStage(appContext, "Loading body model")
        val options = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(
                BaseOptions.builder().setModelAssetPath(POSE_MODEL).setDelegate(Delegate.CPU).build()
            )
            .setRunningMode(RunningMode.VIDEO)
            .setNumPoses(1)
            .setMinPoseDetectionConfidence(0.5f)
            .setMinPosePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .build()
        PoseLandmarker.createFromOptions(appContext, options).also { Log.i(TAG, "Body model loaded") }
    } catch (e: Throwable) {
        Log.e(TAG, "Could not load body model", e)
        onError("Body model failed to load: ${e.message}")
        null
    }

    fun close() {
        try { faceLandmarker?.close() } catch (_: Throwable) {}
        try { poseLandmarker?.close() } catch (_: Throwable) {}
        faceLandmarker = null
        poseLandmarker = null
    }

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
        if (bitmap == null) return
        try {
            process(bitmap)
        } catch (e: Throwable) {
            // Never let a problem in one frame close the app; show it instead.
            Log.e(TAG, "Frame analysis failed", e)
            if (!reportedError) {
                reportedError = true
                onError("Analysis error: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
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

    private fun trace(step: String) {
        if (frameCount <= TRACED_FRAMES) CrashReporter.setStage(appContext, "Frame $frameCount: $step")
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
        val face = faceLandmarker
        val pose = poseLandmarker
        if (face == null && pose == null) return

        frameCount++
        val start = SystemClock.uptimeMillis()
        val timestamp = max(start, lastTimestamp + 1)
        lastTimestamp = timestamp
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()

        val mpImage: MPImage = BitmapImageBuilder(bitmap).build()
        var facePoints: List<Pt>? = null
        var faceScores: List<Score>? = null
        var muscleScores: List<Score>? = null
        var actionUnits: FloatArray? = null
        var posePoints: List<Pt>? = null
        try {
            // Face
            if (face != null) {
                trace("face model")
                val faceResult = face.detectForVideo(mpImage, timestamp)
                val landmarks = faceResult.faceLandmarks().firstOrNull()
                if (landmarks != null) {
                    // z (depth) comes on the same scale as x.
                    val face3d = landmarks.map { P3(it.x() * w, it.y() * h, it.z() * w) }
                    facePoints = face3d.map { Pt(it.x, it.y) }
                    val shapes = faceResult.faceBlendshapes().orElse(null)?.firstOrNull()
                        ?.associate { it.categoryName() to it.score() } ?: emptyMap()
                    trace("face muscles and emotions")
                    val analysis = faceEstimator.estimate(shapes, face3d, timestamp)
                    faceScores = analysis.emotions
                    muscleScores = analysis.muscles
                    actionUnits = analysis.actionUnits
                } else {
                    faceEstimator.onNoFace(timestamp)
                }
            }
            // Body
            if (pose != null) {
                trace("body model")
                val poseResult = pose.detectForVideo(mpImage, timestamp)
                posePoints = poseResult.landmarks().firstOrNull()
                    ?.map { Pt(it.x() * w, it.y() * h, it.visibility().orElse(0f)) }
            }
        } finally {
            mpImage.close()
        }

        trace("body language")
        val body = when {
            pose == null -> BodyLanguageEstimator.Output(null, "Body model not available.", null)
            posePoints != null -> bodyEstimator.estimate(posePoints, timestamp)
            else -> {
                bodyEstimator.reset()
                BodyLanguageEstimator.Output(null, BodyLanguageEstimator.NO_BODY_HINT, null)
            }
        }
        val elapsed = SystemClock.uptimeMillis() - start

        trace("drawing results")
        onResult(
            AnalysisResult(
                imageWidth = bitmap.width,
                imageHeight = bitmap.height,
                facePoints = facePoints,
                posePoints = posePoints,
                faceScores = faceScores,
                muscleScores = muscleScores,
                actionUnits = actionUnits,
                bodyScores = body.scores,
                bodyHint = body.hint,
                calibrating = faceEstimator.isCalibrating,
                calibrated = faceEstimator.isCalibrated,
                inferenceMs = elapsed,
                usingGpu = false,
            )
        )
        if (frameCount == TRACED_FRAMES + 1) CrashReporter.setStage(appContext, "Running normally")
    }
}
