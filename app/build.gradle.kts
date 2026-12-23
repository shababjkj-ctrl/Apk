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
        versionCode = 3
        versionName = "3.0.0"

        ndk {
            abiFilters.add("arm64-v8a")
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
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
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
    implementation("dev.ffmpegkit-maintained:ffmpeg-kit-audio:8.1.9")
}
