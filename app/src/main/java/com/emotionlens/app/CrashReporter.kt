package com.emotionlens.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.Date

/**
 * Remembers why the app closed last time, so it can be shown (and copied) on the next start.
 *  - Kotlin/Java errors: caught and written to a file.
 *  - Crashes inside native libraries (Android 11+): read from Android's own exit records.
 *  - "Last step": the app notes what it is about to do before each risky step.
 */
object CrashReporter {
    private const val PREFS = "emotion_lens_crash"
    private const val KEY_STAGE = "stage"
    private const val KEY_LAST_EXIT = "last_exit_time"
    private const val CRASH_FILE = "last_crash.txt"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                File(app.filesDir, CRASH_FILE).writeText(
                    "Error in app code (thread ${thread.name})\nLast step: ${stage(app)}\n\n$trace"
                )
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Notes what the app is about to do; written to disk at once so it survives a crash. */
    fun setStage(context: Context, stage: String) {
        prefs(context).edit().putString(KEY_STAGE, stage).commit()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun stage(context: Context) = prefs(context).getString(KEY_STAGE, "unknown") ?: "unknown"

    /** Returns a readable report if the app crashed last time (only once per crash), else null. */
    fun takeReport(context: Context): String? {
        val parts = mutableListOf<String>()
        val lastStage = stage(context)

        val javaFile = File(context.filesDir, CRASH_FILE)
        val hadJavaCrash = javaFile.exists()
        if (hadJavaCrash) {
            parts.add(javaFile.readText().take(6000))
            javaFile.delete()
        }

        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val exit = lastExit(context)
                if (exit != null) {
                    val reason = reasonName(exit.reason)
                    val isProblem = exit.reason in setOf(
                        ApplicationExitInfo.REASON_CRASH,
                        ApplicationExitInfo.REASON_CRASH_NATIVE,
                        ApplicationExitInfo.REASON_ANR,
                        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
                        ApplicationExitInfo.REASON_LOW_MEMORY,
                        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
                    )
                    if (isProblem && !(hadJavaCrash && exit.reason == ApplicationExitInfo.REASON_CRASH)) {
                        val text = StringBuilder()
                        text.append("App closed: $reason\n")
                        exit.description?.let { text.append("Details: $it\n") }
                        text.append("Last step: $lastStage\n")
                        text.append("Memory at exit: ${exit.pss / 1024} MB\n")
                        if (Build.VERSION.SDK_INT >= 31 && exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                            val clues = nativeCrashClues(exit)
                            if (clues.isNotEmpty()) text.append("\nCrash details:\n").append(clues)
                        }
                        parts.add(text.toString())
                    }
                }
            } catch (_: Throwable) {
            }
        }

        if (parts.isEmpty()) return null
        parts.add(
            "Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} " +
                "(API ${Build.VERSION.SDK_INT}), ${Build.SUPPORTED_ABIS.joinToString()}\n" +
                "App: ${BuildConfigInfo.version(context)}"
        )
        return parts.joinToString("\n\n")
    }

    /** The newest exit record not shown before. */
    private fun lastExit(context: Context): ApplicationExitInfo? {
        if (Build.VERSION.SDK_INT < 30) return null
        val am = context.getSystemService(ActivityManager::class.java) ?: return null
        val exit = am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() ?: return null
        val prefs = prefs(context)
        if (exit.timestamp <= prefs.getLong(KEY_LAST_EXIT, 0L)) return null
        prefs.edit().putLong(KEY_LAST_EXIT, exit.timestamp).apply()
        return exit
    }

    /** Pulls the readable lines (abort message, function names) out of Android's crash record. */
    private fun nativeCrashClues(exit: ApplicationExitInfo): String {
        if (Build.VERSION.SDK_INT < 31) return ""
        val bytes = exit.traceInputStream?.use { it.readBytes() } ?: return ""
        val strings = mutableListOf<String>()
        val current = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 32..126) {
                current.append(c.toChar())
            } else {
                if (current.length >= 6) strings.add(current.toString())
                current.setLength(0)
            }
        }
        if (current.length >= 6) strings.add(current.toString())
        val useful = strings.filter { s ->
            listOf("Abort", "abort", "signal", "SIG", "fault", "CHECK", "Check", ".so", "mediapipe", "tflite", "::")
                .any { s.contains(it) }
        }.distinct()
        return useful.take(45).joinToString("\n") { it.take(220) }
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "error in app code"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash in a native library"
        ApplicationExitInfo.REASON_ANR -> "app stopped responding"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "phone ran out of memory"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "used too many resources"
        else -> "reason $reason"
    }
}

/** App version text, read from the installed package. */
object BuildConfigInfo {
    fun version(context: Context): String = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName} (${if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else 0})"
    } catch (_: Throwable) {
        "unknown"
    }
}
