plugins { id("com.android.application") }
android {
    namespace = "py.german.rokid.glasses"
    compileSdk = 35
    defaultConfig {
        applicationId = "py.german.rokid.glasses"
        minSdk = 31
        targetSdk = 31
        versionCode = 1
        versionName = "0.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
