plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)

    // 🔥 Firebase
    id("com.google.gms.google-services")
    id("com.google.firebase.crashlytics")

    // Room
    id("com.google.devtools.ksp")
}

import java.util.Properties
import java.io.FileInputStream

repositories {
    google()
    mavenCentral()
    maven { url = uri("https://jitpack.io") }
}

val keystorePropertiesFile = rootProject.file("local.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        load(FileInputStream(keystorePropertiesFile))
    }
}

android {
    namespace = "com.attendcrew.app"
    compileSdk = 36


    defaultConfig {
        applicationId = "com.attendcrew.app"
        minSdk = 23
        targetSdk = 36
        versionCode = 9
        versionName = "1.2.1"
        manifestPlaceholders["adIdEnabled"] = "false" // Disable Ad ID collection for Firebase Analytics
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            storeFile = file(keystoreProperties["MYAPP_UPLOAD_STORE_FILE"].toString())
            storePassword = keystoreProperties["MYAPP_UPLOAD_STORE_PASSWORD"].toString()
            keyAlias = keystoreProperties["MYAPP_UPLOAD_KEY_ALIAS"].toString()
            keyPassword = keystoreProperties["MYAPP_UPLOAD_KEY_PASSWORD"].toString()
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            buildConfigField("String", "API_BASE_URL", "\"https://owned-sandwich-bolt-introductory.trycloudflare.com/api/\"")

            signingConfig = signingConfigs.getByName("release")

            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }

        debug {
            isMinifyEnabled = false
            buildConfigField("String", "API_BASE_URL", "\"https://owned-sandwich-bolt-introductory.trycloudflare.com/api/\"")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    kotlinOptions {
        jvmTarget = "11"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/io.netty.versions.properties"
            excludes += "META-INF/DEPENDENCIES"
        }
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.navigation:navigation-compose:2.7.7")

    // 🌐 Networking
    implementation("com.squareup.retrofit2:retrofit:2.9.0")
    implementation("com.squareup.retrofit2:converter-gson:2.9.0")

    // ✅ Logging (chosen to keep it in release too)
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")

    // 📍 Location
    implementation("com.google.android.gms:play-services-location:21.0.1")

    // 📷 CameraX
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")

    // 🤖 ML
    implementation("org.tensorflow:tensorflow-lite:2.14.0")
    implementation("com.google.mlkit:face-detection:16.1.5")

    // 🔥 Firebase Crashlytics
    implementation("com.google.firebase:firebase-crashlytics-ktx:18.6.3")
    implementation("com.google.firebase:firebase-analytics-ktx:21.6.1")

    // 🔄 Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.7.3")

    // 🎨 Icons
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material:material-icons-extended")

    // 🗄️ Room (offline-first storage)
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // 🔁 WorkManager (background sync)
    implementation("androidx.work:work-runtime-ktx:2.9.0")

    // (optional) Kotlin serialization helpers (useful for storing small JSON blobs)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // 🔐 Encrypted Room (SQLCipher) - using stable version
    implementation("net.zetetic:android-database-sqlcipher:4.5.4")
    implementation("androidx.sqlite:sqlite-ktx:2.4.0")

    // 🔐 Android Keystore-backed encrypted prefs (stores SQLCipher passphrase)
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // 🌐 Google HTTP Client dependencies (required for Tink)
    implementation("com.google.http-client:google-http-client:1.43.3")
    implementation("com.google.http-client:google-http-client-android:1.43.3")

    // ⏰ Joda Time (required for Tink and Google client libraries)
    implementation("joda-time:joda-time:2.12.5")


    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
