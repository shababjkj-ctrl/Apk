plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.ftcgamer.jxebot"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ftcgamer.jxebot"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "2.0.0"

        ndk {
            abiFilters.addAll(setOf("arm64-v8a", "armeabi-v7a"))
        }
    }

    chaquopy {
        defaultConfig {
            version = "3.11"
            val pyBin = System.getenv("CHAQUOPY_PYTHON")
            if (!pyBin.isNullOrBlank()) {
                buildPython(pyBin)
            }
            pip {
                install("requests")
                install("pycryptodome")
                install("python-telegram-bot>=21,<23")
                install("yt-dlp")
                install("edge-tts")
            }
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-full:8.1.7")
}
