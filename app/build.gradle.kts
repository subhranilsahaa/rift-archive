plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.rift.archive"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.rift.archive"
        minSdk = 26
        targetSdk = 34
        versionCode = 14
        versionName = "0.3.11"
        ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
    }
    buildFeatures { aidl = true; buildConfig = true }
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    val privateDebugKey = rootProject.file("development-signing/rift-debug.keystore")
    if (privateDebugKey.isFile) {
        signingConfigs.getByName("debug").apply {
            storeFile = privateDebugKey
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}
dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
