plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.duralink.agent"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.duralink.agent"
        minSdk = 24
        targetSdk = 34
        versionCode = 2
        versionName = "1.1"

        buildConfigField(
            "String",
            "DEFAULT_SERVER_URL",
            "\"https://ais-pre-ltpcyo3tmf4pd7rqyqd2bd-968413587757.asia-northeast1.run.app\""
        )
        buildConfigField("String", "DEFAULT_ROOM_CODE", "\"DURALINK\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
