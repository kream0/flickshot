import java.net.URI
import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Release builds get their version from the tag (v1.2.3 -> versionCode 1002003); test builds
// from branch pushes are "0.dev.<run>" with a small versionCode, so any release updates them.
val runNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val releaseVersionName = System.getenv("FLICKSHOT_VERSION_NAME")?.takeIf { it.isNotBlank() }
val releaseVersionCode = System.getenv("FLICKSHOT_VERSION_CODE")?.toIntOrNull()

// MediaPipe's hand landmarker model (Apache 2.0, ~7.8 MB) isn't committed: it's fetched from
// Google's model bucket (Hugging Face mirror as a fallback) and checked against a pinned SHA-256.
// It's the same file Google's official hand landmarker sample uses.
val modelDir = file("models")
val handModel = File(modelDir, "hand_landmarker.task")
val handModelSha = "fbc2a30080c3c557093b5ddfc334698132eb341044ccee322ccf8bcf3607cde1"
fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
if (!handModel.exists() || sha256(handModel.readBytes()) != handModelSha) {
    val urls = listOf(
        "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task",
        "https://huggingface.co/litert-community/MediaPipe-HandLandmarker-Full/resolve/main/hand_landmarker.task",
    )
    val bytes = urls.firstNotNullOfOrNull { url ->
        runCatching { URI(url).toURL().readBytes() }.getOrNull()?.takeIf { sha256(it) == handModelSha }
    } ?: error("Couldn't download the hand landmarker model with the expected checksum")
    modelDir.mkdirs()
    handModel.writeBytes(bytes)
}

// Where the in-app updater looks for new builds (the latest published release).
val updateRepo = System.getenv("GITHUB_REPOSITORY") ?: "kream0/flickshot"

// A private keystore can be supplied through env vars (see README / the CI workflow).
// Without one, builds are signed with the public dev key in /keystore so updates still
// install over each other.
val releaseKeystore = System.getenv("FLICKSHOT_KEYSTORE")?.takeIf { it.isNotBlank() && file(it).exists() }

android {
    namespace = "app.flickshot"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.flickshot"
        minSdk = 28
        targetSdk = 36
        versionCode = releaseVersionCode ?: runNumber
        versionName = releaseVersionName ?: "0.dev.$runNumber"
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        // The phone is arm64; dropping the other ABIs of MediaPipe's native code halves the APK.
        ndk { abiFilters += "arm64-v8a" }
    }

    sourceSets["main"].assets.srcDir(modelDir)

    signingConfigs {
        create("sideload") {
            if (releaseKeystore != null) {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("FLICKSHOT_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("FLICKSHOT_KEY_ALIAS")
                keyPassword = System.getenv("FLICKSHOT_KEY_PASSWORD")
            } else {
                storeFile = rootProject.file("keystore/flickshot-dev.jks")
                storeType = "pkcs12"
                storePassword = "flickshot-dev"
                keyAlias = "flickshot"
                keyPassword = "flickshot-dev"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("sideload")
        }
        debug {
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("sideload")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // MediaPipe memory-maps the model straight out of the APK: it must not be compressed.
    androidResources {
        noCompress += listOf("task", "tflite")
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
            )
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)

    implementation(libs.mediapipe.tasks.vision)

    // The engine (flick detection, game) is plain Kotlin, tested on the JVM.
    testImplementation(libs.junit)
}
