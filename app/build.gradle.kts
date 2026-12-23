plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val jrsApiToken = (System.getenv("JRS_API_TOKEN") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
val jrsUserId = (System.getenv("JRS_USER_ID") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")

android {
    namespace = "com.jrs.courseapp"
    compileSdk = 34

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        buildConfigField("String", "JRS_API_TOKEN", "\"${System.getenv(\"JRS_API_TOKEN\") ?: \"\"}\"")
        buildConfigField("String", "JRS_USER_ID", "\"${System.getenv(\"JRS_USER_ID\") ?: \"\"}\"")
        applicationId = "com.jrs.courseapp"
        minSdk = 24
        targetSdk = 34
        versionCode = 3
        versionName = "3.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // Coroutines & Networking
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Media3 ExoPlayer (Native HLS .m3u8 + Custom Headers)
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.4.1")

    // Maintained FFmpegKit for offline HLS remuxing
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-full:8.1.7")
    implementation("androidx.media3:media3-ui:1.4.1")
}
