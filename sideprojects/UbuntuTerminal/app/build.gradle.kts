plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.ubuntuterminal"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.ubuntuterminal"
        minSdk = 24
        // ⚠️ IMPORTANT: targetSdk must stay <= 28.
        // Since Android 10, apps targeting SDK 29+ are forbidden from executing
        // binaries stored in their app-data directory (SELinux W^X policy).
        // Running the Ubuntu rootfs through PRoot requires exactly that,
        // which is why Termux / UserLAnd / AnLinux also target SDK 28.
        targetSdk = 28
        versionCode = 37
        versionName = "1.30"

        ndk {
            // Architectures that have both a Termux PRoot build and an
            // ubuntu-base rootfs: 64/32-bit ARM + 64-bit x86 (emulators).
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    packaging {
        jniLibs {
            // Must be true: the PRoot binaries bundled under jniLibs have to be
            // EXTRACTED to disk (nativeLibraryDir) so we can exec() them.
            useLegacyPackaging = true
        }
    }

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
