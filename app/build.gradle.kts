import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

android {
    namespace = "com.ftcgamerglory.bot"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ftcgamerglory.bot"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"

        val firebaseDbUrl = (System.getenv("FTC_FIREBASE_DB_URL") ?: "").trim().ifEmpty {
            "https://ftc-glory-default-rtdb.firebaseio.com"
        }
        val firebaseProps = Properties().apply {
            val propsFile = rootProject.file("firebase.properties")
            if (propsFile.exists()) propsFile.inputStream().use { load(it) }
        }
        val firebaseApiKey = (System.getenv("FTC_FIREBASE_API_KEY") ?: firebaseProps.getProperty("apiKey", "")).trim()
        val firebaseAdminEmail = (System.getenv("FTC_FIREBASE_ADMIN_EMAIL") ?: firebaseProps.getProperty("adminEmail", "")).trim()
        buildConfigField("String", "FIREBASE_API_KEY", "\"${firebaseApiKey.replace("\"", "\\\"")}\"")
        buildConfigField("String", "FIREBASE_ADMIN_EMAIL", "\"${firebaseAdminEmail.replace("\"", "\\\"")}\"")
        buildConfigField(
            "String",
            "FIREBASE_DB_URL",
            "\"${firebaseDbUrl.replace("\"", "\\\"")}\""
        )

        val adminBackendUrl = (System.getenv("FTC_ADMIN_BACKEND_URL") ?: "").trim()
        buildConfigField(
            "String",
            "ADMIN_BACKEND_URL",
            "\"${adminBackendUrl.replace("\"", "\\\"")}\""
        )

        val expectedSigSha256 = (System.getenv("FTC_EXPECTED_SIG_SHA256") ?: "").trim()
        buildConfigField(
            "String",
            "EXPECTED_SIG_SHA256",
            "\"${expectedSigSha256.replace("\"", "\\\"")}\""
        )

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        jniLibs {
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

chaquopy {
    defaultConfig {
        version = "3.11"
        val customBuildPython = (System.getenv("CHAQUOPY_BUILD_PYTHON") ?: "").trim()
        if (customBuildPython.isNotEmpty()) {
            buildPython(customBuildPython)
        }
        pip {
            options("--prefer-binary")
            install("aiohttp==3.9.1")
            install("yarl==1.9.3")
            install("multidict==5.1.0")
            install("frozenlist==1.4.0")
            install("httpx>=0.25.0")
            install("requests>=2.31.0")
            install("pycryptodome==3.21.0")
            install("protobuf==7.35.1")
            install("protobuf-decoder>=0.2.0")
            install("blackboxprotobuf>=1.0.1")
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
