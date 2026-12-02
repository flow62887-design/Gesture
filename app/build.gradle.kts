plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.jarvisvoice.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jarvisvoice.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 50
        versionName = "5.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // Release signing comes ONLY from environment / CI secrets.
    // The CI workflow decodes KEYSTORE_B64 into a file and passes
    // KEYSTORE_PATH / KEYSTORE_PASS / KEY_ALIAS / KEY_PASS.
    // No password value is ever stored in this repo.
    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASS")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }

    // وضع الإشارات: ملف الموديل لازم يتقرأ من assets كملف مش مضغوط.
    androidResources {
        noCompress += "task"
    }

    // منع تكرار ملفات الميتاداتا بين MediaPipe وCameraX وقت التجميع.
    packaging {
        resources {
            excludes += setOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/*.kotlin_module",
            )
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.security.crypto)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.workmanager)
    implementation(libs.org.json)
    // Explicit (was only transitive via room-ktx): LiveSession/OfflineSession
    // use runBlocking/launch for the suspend MemoryRepository calls.
    implementation(libs.kotlinx.coroutines.android)
    // ONNX Runtime classes for the Moonshine offline STT (jar from the 4.21.7 source tree).
    implementation(files("libs/onnxruntime-android-1.23.2-classes.jar"))
    // وضع الإشارات: كاميرا أمامية + تعرف إشارات اليد على الجهاز
    // (الموديل في app/src/main/assets/gesture_recognizer.task).
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.mediapipe.tasks.vision)

    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.tooling.preview)
    debugImplementation(libs.androidx.ui.tooling.preview)
}
