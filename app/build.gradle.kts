plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.ftcgamerglory.bot"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ftcgamerglory.bot"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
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

chaquopy {
    defaultConfig {
        version = "3.11"
        // Chaquopy build-time Python must match the app's Python 3.11.
        buildPython("python3.11")
        pip {
            options("--prefer-binary")
            install("aiohttp>=3.9.0")
            install("httpx>=0.25.0")
            install("requests>=2.31.0")
            install("pycryptodome>=3.20.0")
            install("protobuf>=7.35.1")
            install("protobuf-decoder>=0.2.0")
            install("colorama>=0.4.6")
            install("google-play-scraper>=1.2.4")
            install("urllib3>=2.0.0")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.webkit:webkit:1.11.0")
}
