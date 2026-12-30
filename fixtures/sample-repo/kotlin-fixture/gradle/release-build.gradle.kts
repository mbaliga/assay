// Deliberately insecure release configuration for the Gradle Semgrep rules. Not part of the build:
// settings.gradle.kts never includes kotlin-fixture/, so Gradle never evaluates this file.
android {
    signingConfigs {
        create("upload") {
            storeFile = file("upload.jks")
            storePassword = "hunter2-upload-store"
            keyAlias = "upload"
            keyPassword = "hunter2-upload-key"
            storePassword = System.getenv("ASSAY_SAMPLE_STORE_PASSWORD") ?: "hunter2-fallback-store"
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}
