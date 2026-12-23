import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.facesorter.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.sambhavjain.faceorbit"
        minSdk = 29
        targetSdk = 36
        versionCode = 38
        versionName = "1.33.0"
        ndk { abiFilters += listOf("arm64-v8a") }       // all current phones; keeps the APK small
    }
    // upload key: kept in keystore.properties + upload-key.jks next to this project (never share them)
    val keys = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
    signingConfigs {
        create("upload") {
            if (keys.isNotEmpty()) {
                storeFile = rootProject.file(keys.getProperty("storeFile"))
                storePassword = keys.getProperty("storePassword")
                keyAlias = keys.getProperty("keyAlias")
                keyPassword = keys.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            buildConfigField("boolean", "PLAY", "false")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("upload")
        }
        debug { buildConfigField("boolean", "PLAY", "false") }
        // The Play Store build: `gradle :app:bundlePlay`. Only publishable face models, no self-update.
        create("play") {
            initWith(getByName("release"))
            buildConfigField("boolean", "PLAY", "true")
            matchingFallbacks += "release"
        }
        // The personal edition with the InsightFace models, installed beside the Play one: `gradle :app:assemblePro`
        create("pro") {
            initWith(getByName("release"))
            applicationIdSuffix = ".pro"
            matchingFallbacks += "release"
        }
    }
    sourceSets.getByName("pro").assets.srcDir("src/release/assets")
    // the InsightFace models (non-commercial) are in the builds shared outside Play only
    sourceSets.getByName("debug").assets.srcDir("src/release/assets")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    androidResources { noCompress += listOf("onnx", "tflite") }
    packaging {
        resources.excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/*.kotlin_module", "DebugProbesKt.bin")
    }
}

// Play needs a version code above anything already uploaded there
androidComponents { onVariants(selector().withBuildType("play")) { v -> v.outputs.forEach { it.versionCode.set(103); it.versionName.set("2.0.3") } } }

dependencies {
    implementation(project(":facecore"))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("io.coil-kt:coil-compose:2.7.0")
    for (part in listOf("camera-core", "camera-camera2", "camera-lifecycle", "camera-view"))
        implementation("androidx.camera:$part:1.4.2")              // live selfie check
    implementation("com.google.zxing:core:3.5.3")                 // draws the invite QR code (Apache-2.0)
    implementation("com.google.ai.edge.litert:litert:1.4.0")       // runs the NIMA models
    implementation("com.google.mlkit:face-detection:16.1.7")      // on-device: eyes open, smile
    implementation("com.google.mlkit:text-recognition-devanagari:16.0.1")   // on-device: words in screenshots (Hindi, English)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
