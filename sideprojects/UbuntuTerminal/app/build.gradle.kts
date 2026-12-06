plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.ubuntuterminal"
    compileSdk = 34

    defaultConfig {
        // Built as a library (AAR) and embedded in Sketchware Arena ("Terminal Android").
        // ⚠️ The host app's targetSdk must stay <= 28: since Android 10, apps targeting
        // SDK 29+ can't execute binaries from their data directory (SELinux W^X), which
        // PRoot needs (same reason Termux / UserLAnd / AnLinux target SDK 28).
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")

        ndk {
            // Architectures that have both a Termux PRoot build and an
            // ubuntu-base rootfs: 64/32-bit ARM + 64-bit x86 (emulators).
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    // The host app must package jniLibs with useLegacyPackaging = true: the PRoot binaries
    // bundled under jniLibs have to be EXTRACTED to nativeLibraryDir so they can be exec()'d.

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Termux terminal emulation + terminal view libraries (JitPack)
}
