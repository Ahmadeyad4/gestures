plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.imaati"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.imaati"
        minSdk = 26
        targetSdk = 34
        // versionCode/versionName track the GitHub release tag number
        // (workflow publishes tag v<run_number> and passes
        // -PversionCode=<run_number>).
        val vc = (findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionCode = vc
        versionName = vc.toString()
    }

    signingConfigs {
        // Fixed release key from the first release, so updates install
        // over the old version. The workflow decrypts the keystore from
        // signing/release.jks.enc with the KEYSTORE_PASSWORD secret and
        // passes its path/password via environment variables. The key
        // itself and its password never live in this repo in plain form.
        // Without those variables (local builds) it falls back to debug.
        create("releaseKey") {
            val ksPath = System.getenv("KEYSTORE_PATH")
            if (!ksPath.isNullOrBlank()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS") ?: "imaati"
                keyPassword = System.getenv("KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (!System.getenv("KEYSTORE_PATH").isNullOrBlank()) {
                signingConfigs.getByName("releaseKey")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // CameraX: front camera preview (trial mode) + light image analysis.
    // 1.3.4 matches compileSdk 34 / AGP 8.5.2, same toolchain as the
    // owner's other apps; newer CameraX lines need a newer compileSdk.
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")
    // LifecycleRegistry/LifecycleOwner for binding CameraX in the
    // activity and in the foreground service without AppCompat.
    implementation("androidx.lifecycle:lifecycle-runtime:2.8.4")
    // MediaPipe Hand Landmarker, on-device only. The model file
    // (hand_landmarker.task) is downloaded by CI into assets before
    // building; it is not committed to the repo. 0.10.21 is pinned for
    // the same compileSdk 34 toolchain reason as CameraX above.
    implementation("com.google.mediapipe:tasks-vision:0.10.21")
}
