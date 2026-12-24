plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "py.german.rokid.launcher"
    compileSdk = 35
    defaultConfig {
        applicationId = "py.german.rokid.hub.glasses"
        minSdk = 31
        targetSdk = 31
        versionCode = 1
        versionName = "0.4.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("com.rokid.cxr:cxr-service-bridge:1.0-20260715.121510-107") }
