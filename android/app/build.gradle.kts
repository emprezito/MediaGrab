// AGP 9+ has built-in Kotlin support - do NOT apply org.jetbrains.kotlin.android.
// The Compose compiler plugin (version declared in the root build) IS applied here.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.mediagrab.app"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.mediagrab.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 11
        versionName = "2.3.1"
        ndk {
            abiFilters += listOf("x86", "x86_64", "armeabi-v7a", "arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // Still used by LoginActivity (WebView screen kept as a classic View screen).
        viewBinding = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    // Split APKs by ABI: phones get a small arm64-v8a APK (~60 MB, only that
    // phone's native yt-dlp/ffmpeg/python libs) instead of the 197 MB universal.
    // Universal APK is still built so x86 emulators / older phones keep working.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = true
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")

    // Jetpack Compose (Option B UI rebuild). BOM pins aligned Compose versions.
    // BOM 2026.08 = Compose 1.12 (compileSdk 37.0). Newer BOMs (1.13) require 37.1.
    val composeBom = platform("androidx.compose:compose-bom:2026.08.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    // Extended pack for Download/Folder/VideoLibrary icons (not in core).
    // NOTE: never use painterResource(android.R.drawable.*) - Compose rejects
    // system drawables and crashes (v2.0 launch crash, fixed in 2.0.2).
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Coil 3 for thumbnail loading in the link preview.
    // Coil 3.3.0: later 3.7.0 requires compileSdk 37.1+ (we compile against 37.0).
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
}
