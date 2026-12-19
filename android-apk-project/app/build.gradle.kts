plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.ftc.glory"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ftc.glory"
        minSdk = 24
        targetSdk = 34
        versionCode = 51
        versionName = "5.1"
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"http://127.0.0.1:20000\"")

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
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
    buildFeatures {
        buildConfig = true
    }
}

chaquopy {
    defaultConfig {
        version = "3.11"
        pip {
            install("aiohttp==3.9.1")
            install("yarl==1.9.3")
            install("multidict==5.1.0")
            install("frozenlist==1.4.0")
            install("pycryptodome==3.21.0")
            install("protobuf==4.25.5")
            install("httpx>=0.25.0")
            install("requests>=2.31.0")
            install("urllib3>=2.0.0")
            install("colorama>=0.4.6")
            install("protobuf-decoder>=0.2.0")
            install("google-play-scraper>=1.2.4")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
