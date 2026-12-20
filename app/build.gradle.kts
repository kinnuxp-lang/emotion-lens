import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

android {
    namespace = "com.emotionlens.app"
    compileSdk = 35

    defaultConfig {
        // New app ID: installs as its own app, separate from the old "Emotion Lens".
        applicationId = "com.emotionscanner.app"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "2.0.$buildNumber"

        ndk {
            // Real phones use ARM chips; leaving out PC chip types keeps the download small.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // One permanent signing key for every build, so updates install over the previous version.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // MediaPipe reads its model files straight out of the APK, so keep them uncompressed.
    androidResources {
        noCompress.add("task")
    }
}

dependencies {
    val camerax = "1.4.1"
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("com.google.mediapipe:tasks-vision:0.10.21")

    testImplementation("junit:junit:4.13.2")
}

// ---------------------------------------------------------------------------
// Download Google's MediaPipe models (face + body) into the app the first time
// the project is built, so they don't have to be stored in the repository.
// ---------------------------------------------------------------------------
val assetsDir = layout.projectDirectory.dir("src/main/assets").asFile
val models = mapOf(
    "face_landmarker.task" to
        "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task",
    "pose_landmarker_full.task" to
        "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/1/pose_landmarker_full.task",
    "hand_landmarker.task" to
        "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task",
)

val downloadModels by tasks.registering {
    description = "Downloads the MediaPipe face and pose models into src/main/assets"
    doLast {
        assetsDir.mkdirs()
        models.forEach { (name, url) ->
            val target = File(assetsDir, name)
            if (!target.exists() || target.length() == 0L) {
                logger.lifecycle("Downloading $name ...")
                val tmp = File(assetsDir, "$name.part")
                URI(url).toURL().openStream().use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                tmp.renameTo(target)
            }
        }
    }
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(downloadModels)
}
