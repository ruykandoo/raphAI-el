plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("kotlin-android")
}

android {
    namespace = "com.raphael.ondevice"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.raphael.ondevice"
        minSdk = 28  // Android 9+ for foreground service types
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        // Native library configuration
        ndk {
            abiFilters.addAll(listOf("arm64-v8a"))  // Realme 16 Pro 5G is arm64
        }

        // Java 17 for modern APIs
        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
        }
        kotlinOptions {
            jvmTarget = "17"
        }

        // Large heap for model loading
        manifestPlaceholders["largeHeap"] = "true"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug") // TODO: add release signing
        }
        debug {
            isDebuggable = true
            isMinifyEnabled = false
        }
    }

    // CMake for native libraries
    externalNativeBuild {
        cmake {
            path = "src/main/cpp/CMakeLists.txt"
            version = "3.22.1"
        }
    }

    // Packaging options for native libs and models
    packagingOptions {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/lib/arm64-v8a/libc++_shared.so"
        }
    }

    // Splits for APK size (optional)
    splits {
        abi {
            enable = true
            reset()
            include "arm64-v8a"
            universalApk = false
        }
    }
}

// Dependencies
dependencies {
    // AndroidX Core & Lifecycle
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.4")
    implementation("androidx.activity:activity-ktx:1.9.0")

    // UI
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")

    // Coroutines & Flow
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.0")

    // Room (optional, for call history)
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // DataStore (preferences)
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Navigation
    implementation("androidx.navigation:navigation-fragment-ktx:2.7.7")
    implementation("androidx.navigation:navigation-ui-ktx:2.7.7")

    // WorkManager (for background model downloads)
    implementation("androidx.work:work-runtime-ktx:2.9.0")

    // Logging
    implementation("com.jakewharton.timber:timber:5.0.1")

    // JSON (for daemon RPC, function calling)
    implementation("com.google.code.gson:gson:2.10.1")

    // OkHttp (daemon RPC)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")

    // Crypto (HMAC for daemon)
    implementation("org.bouncycastle:bcprov-jdk18on:1.78")

    // Testing
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
}

// KSP for Room
plugins {
    id("com.google.devtools.ksp") version "1.9.20-1.0.14" apply false
}