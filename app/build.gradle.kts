plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.storyanalyser"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.storyanalyser"
        minSdk = 26
        targetSdk = 36
        versionCode = 45
        versionName = "1.18.3"
    }

    signingConfigs {
        // the project's own key: every build made from this source installs over the previous one
        getByName("debug") {
            storeFile = file("keystore/story-analyser.keystore")
            storePassword = "storyanalyser"
            keyAlias = "story"
            keyPassword = "storyanalyser"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the project's own key (app/keystore), so it installs for personal use; replace for distribution.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric + native graphics grow large: a fresh JVM per test class keeps the suite within CI memory
        unitTests.all { it.maxHeapSize = "2g"; it.forkEvery = 1 }
    }

    // LibVLC ships native decoders per ABI: one APK per ARM ABI keeps each download small.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/versions/9/previous-compilation-data.bin")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.foundation.ExperimentalFoundationApi",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi",
            "kotlinx.coroutines.FlowPreview",
        )
    }
}

dependencies {
    implementation(project(":data"))
    implementation(project(":parser:book"))
    // books: PDF text and bookmarks (Apache-2.0); page pictures use Android's own PdfRenderer
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // text of scanned PDF pages (model delivered by Google Play services, keeps the APK small)
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.1")

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.paging.compose)
    implementation(libs.work.runtime.ktx)
    implementation(libs.coil.compose)
    // Animated GIF / WebP CGs, and video CGs (Ren'Py Movie images, RPG Maker movies)
    implementation(libs.coil.gif)
    implementation(libs.coil.svg)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    // Fallback player for what ExoPlayer can't decode (AVI/DivX/Xvid, MPEG-1/2, Theora .ogv...).
    implementation("org.videolan.android:libvlc-all:3.7.6") { exclude(group = "org.jetbrains.kotlin") }
    // on-device picture check for the adult-scenes finder (a 6 MB image model in assets)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    // On-device face detection (model delivered by Google Play services, keeps the APK small) for the "Is this <character>?" picker.
    implementation(libs.mlkit.face.detection)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
