plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.netpulse.monitor"
    compileSdk = 35

    val ciVersionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
    val ciVersionName = (project.findProperty("versionName") as String?)?.ifBlank { null } ?: "1.0.0"
    val ciGithubRepo = ((project.findProperty("githubRepo") as String?) ?: "")
        .trim()
        .replace("\"", "")
    val ciBuildEpoch = (project.findProperty("buildEpoch") as String?)?.toLongOrNull() ?: 0L
    val ciBuildSha = ((project.findProperty("buildSha") as String?) ?: "")
        .trim()
        .replace("\"", "")

    defaultConfig {
        applicationId = "com.netpulse.monitor"
        minSdk = 26
        targetSdk = 35
        versionCode = ciVersionCode
        versionName = ciVersionName
        buildConfigField("String", "STUDIO_API_BASE", "\"https://ais-dev-vw5zztlmg2mmqjqeo7yzkm-299740697924.asia-southeast1.run.app\"")
        buildConfigField("String", "GITHUB_REPO", "\"$ciGithubRepo\"")
        buildConfigField("long", "BUILD_EPOCH", "${ciBuildEpoch}L")
        buildConfigField("String", "BUILD_SHA", "\"$ciBuildSha\"")
    }

    signingConfigs {
        getByName("debug") {
            val repoKeystore = file("ftc-debug.p12")
            if (repoKeystore.exists()) {
                storeFile = repoKeystore
                storeType = "PKCS12"
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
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

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
