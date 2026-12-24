plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "py.german.rokid.phone"
    compileSdk = 35
    defaultConfig {
        applicationId = "py.german.rokid.hub.phone"
        minSdk = 28
        targetSdk = 35
        versionCode = 5
        versionName = "0.4.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies { implementation("com.rokid.cxr:client-l:1.1.2") }
