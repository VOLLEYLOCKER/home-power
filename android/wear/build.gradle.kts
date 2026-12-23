plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ua.home.gridguard.wear"
    compileSdk = 34
    defaultConfig {
        applicationId = "ua.home.gridguard"
        minSdk = 30
        targetSdk = 34
        versionCode = (project.findProperty("vCode") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("vCode") as String?) ?: "1.0"
    }
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
}
