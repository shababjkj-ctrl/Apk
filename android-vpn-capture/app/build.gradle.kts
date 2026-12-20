plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val propVersionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
val propVersionName = (project.findProperty("versionName") as String?) ?: "1.0.0"

android {
    namespace = "com.nettrace.vpncapture"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.nettrace.vpncapture"
        minSdk = 24
        targetSdk = 34
        versionCode = propVersionCode
        versionName = propVersionName
    }

    val ksPath = System.getenv("NETTRACE_KEYSTORE_PATH")
    val ksFile = if (!ksPath.isNullOrBlank()) file(ksPath) else null

    signingConfigs {
        if (ksFile != null && ksFile.exists()) {
            create("release") {
                storeFile = ksFile
                storePassword = System.getenv("NETTRACE_KEYSTORE_PASS") ?: "nettracepass"
                keyAlias = System.getenv("NETTRACE_KEY_ALIAS") ?: "nettrace"
                keyPassword = System.getenv("NETTRACE_KEY_PASS") ?: "nettracepass"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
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
        viewBinding = true
        buildConfig = true
        aidl = true
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/INDEX.LIST",
                "META-INF/*.kotlin_module"
            )
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
