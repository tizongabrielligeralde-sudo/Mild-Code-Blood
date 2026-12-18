plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.ragdollgore"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.ragdollgore"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "0.2"
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
