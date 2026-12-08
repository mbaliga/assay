plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "dev.assayjourney"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.assayjourney"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
