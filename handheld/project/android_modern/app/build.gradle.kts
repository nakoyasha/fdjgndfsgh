plugins {
    id("com.android.application")
}

android {
    // Java package of the sources. Must stay com.mojang.minecraftpe: the JNI
    // function names in the native library are derived from it.
    namespace = "com.mojang.minecraftpe"

    compileSdk = 36
    ndkVersion = "29.0.14206865"

    defaultConfig {
        // Install id. Deliberately different from Mojang's package so this
        // build can't clash with (or be mistaken for) an official install.
        applicationId = "com.recreation.minecraftpe"

        minSdk = 21          // lowest API level current NDKs support
        targetSdk = 36       // Google Play requirement from 31 Aug 2026
        versionCode = 6006
        versionName = "0.6.0"

        ndk {
            // 64-bit is mandatory for current devices; v7a keeps older phones
            // working; x86_64 for emulators / ChromeOS.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_static",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    sourceSets {
        getByName("main") {
            // Game textures/fonts/lang, shared with the legacy project
            assets.srcDirs("../../android/assets")
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            // Signed with the debug key so `assembleRelease` gives an
            // installable APK out of the box. Replace with your own
            // signingConfig before distributing anywhere.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // Store .so files uncompressed and page-aligned (16 KB ready)
            useLegacyPackaging = false
        }
    }

    lint {
        // PreferenceActivity & co. are deprecated but still fully supported
        abortOnError = false
        checkReleaseBuilds = false
    }
}
