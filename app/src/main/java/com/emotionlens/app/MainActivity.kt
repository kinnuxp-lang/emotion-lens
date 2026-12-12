package com.emotionlens.app

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var overlay: OverlayView
    private lateinit var faceBars: ScoreBarsView
    private lateinit var bodyBars: ScoreBarsView
    private lateinit var summaryText: TextView
    private lateinit var hintText: TextView
    private lateinit var perfText: TextView

    private lateinit var analysisExecutor: ExecutorService
    @Volatile private var analyzer: FrameAnalyzer? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var wasCalibrating = false
    private var cameraStarted = false
    private var stickyError: String? = null
    /** Right-hand panel: facial muscles (true) or body language (false). */
    private var showMuscles = true
    private lateinit var panelButton: Button

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else showPermissionNeeded()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        CrashReporter.install(this)
        val crashReport = CrashReporter.takeReport(this)
        CrashReporter.setStage(this, "Opening the screen")
        setContentView(R.layout.activity_main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        previewView = findViewById(R.id.preview)
        overlay = findViewById(R.id.overlay)
        faceBars = findViewById(R.id.faceBars)
        bodyBars = findViewById(R.id.bodyBars)
        summaryText = findViewById(R.id.summary)
        hintText = findViewById(R.id.hint)
        perfText = findViewById(R.id.perf)
        faceBars.title = getString(R.string.face_title)
        bodyBars.title = getString(R.string.muscles_title)
        bodyBars.labelFraction = 0.64f
        faceBars.setScores(null, getString(R.string.loading))
        bodyBars.setScores(null, getString(R.string.loading))
        applyInsets()

        findViewById<Button>(R.id.flipButton).setOnClickListener { flipCamera() }
        findViewById<Button>(R.id.infoButton).setOnClickListener { showInfo() }
        panelButton = findViewById(R.id.panelButton)
        panelButton.setOnClickListener {
            showMuscles = !showMuscles
            bodyBars.title = getString(if (showMuscles) R.string.muscles_title else R.string.body_title)
            bodyBars.labelFraction = if (showMuscles) 0.64f else 0.40f
            panelButton.setText(if (showMuscles) R.string.show_body else R.string.show_muscles)
        }
        findViewById<Button>(R.id.neutralButton).apply {
            setOnClickListener {
                analyzer?.requestCalibration()
                Toast.makeText(this@MainActivity, R.string.calibrate_toast, Toast.LENGTH_LONG).show()
            }
        }

        // Load the AI models on the same background thread that analyses frames.
        analysisExecutor = Executors.newSingleThreadExecutor()
        analysisExecutor.execute {
            CrashReporter.setStage(this, "Loading AI models")
            analyzer = FrameAnalyzer(
                this,
                onResult = { r -> runOnUiThread { showResult(r) } },
                onError = { msg -> runOnUiThread { showError(msg) } },
            ).also { it.isFrontCamera = lensFacing == CameraSelector.LENS_FACING_FRONT }
        }

        if (crashReport != null) showCrashReport(crashReport)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.execute { analyzer?.close() }
        analysisExecutor.shutdown()
    }

    /** Keep the top bar and bottom panel clear of the status bar, notch and navigation bar. */
    private fun applyInsets() {
        val topBar = findViewById<View>(R.id.topBar)
        val bottomPanel = findViewById<View>(R.id.bottomPanel)
        val topPad = intArrayOf(topBar.paddingLeft, topBar.paddingTop, topBar.paddingRight, topBar.paddingBottom)
        val bottomPad = intArrayOf(
            bottomPanel.paddingLeft, bottomPanel.paddingTop, bottomPanel.paddingRight, bottomPanel.paddingBottom,
        )
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            topBar.setPadding(topPad[0] + bars.left, topPad[1] + bars.top, topPad[2] + bars.right, topPad[3])
            bottomPanel.setPadding(
                bottomPad[0] + bars.left, bottomPad[1], bottomPad[2] + bars.right, bottomPad[3] + bars.bottom,
            )
            insets
        }
    }

    private fun startCamera() {
        if (cameraStarted) return
        cameraStarted = true
        summaryText.setText(R.string.loading)
        summaryText.setOnClickListener(null)
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                bindCamera()
            } catch (e: Exception) {
                Log.e("EmotionLens", "Camera start failed", e)
                cameraStarted = false
                showError(getString(R.string.camera_error))
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun hasLens(provider: ProcessCameraProvider, facing: Int): Boolean = try {
        provider.hasCamera(CameraSelector.Builder().requireLensFacing(facing).build())
    } catch (e: Exception) {
        false
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        if (!hasLens(provider, lensFacing)) {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            if (!hasLens(provider, lensFacing)) {
                showError(getString(R.string.camera_error))
                return
            }
        }
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

        val previewSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()
        val preview = Preview.Builder()
            .setResolutionSelector(previewSelector)
            .build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }

        val analysisSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
            )
            .build()
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(analysisSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()
        analysis.setAnalyzer(analysisExecutor) { image ->
            val a = analyzer
            if (a == null) image.close() else a.analyze(image)
        }

        analyzer?.isFrontCamera = lensFacing == CameraSelector.LENS_FACING_FRONT
        analyzer?.requestReset()
        try {
            CrashReporter.setStage(this, "Starting camera")
            provider.unbindAll()
            provider.bindToLifecycle(this, selector, preview, analysis)
        } catch (e: Exception) {
            Log.e("EmotionLens", "Camera bind failed", e)
            showError(getString(R.string.camera_error))
        }
    }

    private fun flipCamera() {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        overlay.setResult(null)
        bindCamera()
    }

    private fun showResult(r: AnalysisResult) {
        try {
            updateScreen(r)
        } catch (e: Exception) {
            Log.e("EmotionLens", "Could not update screen", e)
            showError("Display error: ${e.message}")
        }
    }

    private fun updateScreen(r: AnalysisResult) {
        overlay.setResult(r)
        faceBars.setScores(r.faceScores, getString(R.string.no_face))
        if (showMuscles) {
            bodyBars.setScores(r.muscleScores, getString(R.string.no_face_short))
        } else {
            bodyBars.setScores(r.bodyScores, r.bodyHint ?: getString(R.string.no_body))
        }

        val face = r.faceScores?.maxByOrNull { it.value }
        val body = r.bodyScores?.maxByOrNull { it.value }
        summaryText.text = when {
            face == null && body == null -> getString(R.string.no_person)
            else -> listOfNotNull(
                face?.let { "Face: ${it.label} ${(it.value * 100).toInt()}%" },
                body?.let { "Body: ${it.label} ${(it.value * 100).toInt()}%" },
            ).joinToString("   ·   ")
        }

        val hints = mutableListOf<String>()
        stickyError?.let { hints.add(it) }
        if (r.calibrating) hints.add(getString(R.string.calibrating))
        if (r.bodyScores != null && r.bodyHint != null) hints.add(r.bodyHint)
        hintText.text = hints.joinToString("\n")
        hintText.visibility = if (hints.isEmpty()) View.GONE else View.VISIBLE

        if (wasCalibrating && !r.calibrating) {
            Toast.makeText(this, R.string.calibrated_toast, Toast.LENGTH_SHORT).show()
        }
        wasCalibrating = r.calibrating

        perfText.text = getString(
            R.string.perf_format,
            if (r.usingGpu) "GPU" else "CPU",
            r.inferenceMs,
            if (r.calibrated) getString(R.string.neutral_set) else "",
        )
    }

    private fun showError(message: String) {
        stickyError = message
        hintText.text = message
        hintText.visibility = View.VISIBLE
    }

    private fun showPermissionNeeded() {
        summaryText.setText(R.string.permission_needed)
        summaryText.setOnClickListener {
            if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                permissionLauncher.launch(Manifest.permission.CAMERA)
            } else {
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Came back from Settings with the permission now granted.
        if (!cameraStarted &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        }
    }

    /** Shows why the app closed last time, with a button to copy the details. */
    private fun showCrashReport(report: String) {
        AlertDialog.Builder(this)
            .setTitle(R.string.crash_title)
            .setMessage(getString(R.string.crash_intro) + "\n\n" + report)
            .setPositiveButton(R.string.crash_copy) { _, _ ->
                val clipboard = getSystemService(ClipboardManager::class.java)
                clipboard?.setPrimaryClip(ClipData.newPlainText("Emotion Scanner crash report", report))
                Toast.makeText(this, R.string.crash_copied, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(R.string.crash_close, null)
            .show()
    }

    private fun showInfo() {
        AlertDialog.Builder(this)
            .setTitle(R.string.info_title)
            .setMessage(R.string.info_text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
