plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.takahirom.roborazzi")
}

android {
    namespace = "dev.assay"
    compileSdk = 36

    defaultConfig {
        // Owner decision D1 (2026-11-29): com.asoc.assay. The namespace and Kotlin package stay dev.assay.
        applicationId = "com.asoc.assay"
        minSdk = 31
        targetSdk = 36
        versionCode = 5
        versionName = "1.4.0"
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    // Release signing comes only from the environment (CI secrets); nothing about it is committed. Without
    // ASSAY_KEYSTORE_FILE the release build is still minified and shrunk, but left unsigned.
    signingConfigs {
        val keystoreFile = System.getenv("ASSAY_KEYSTORE_FILE")
        if (!keystoreFile.isNullOrBlank()) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("ASSAY_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ASSAY_KEY_ALIAS")
                keyPassword = System.getenv("ASSAY_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.systemProperty("robolectric.pixelCopyRenderMode", "hardware") }
            // Optional: run Robolectric from a pre-downloaded android-all jar directory
            // (-ProbolectricDependencyDir=...), for hosts where Maven Central rate-limits.
            providers.gradleProperty("robolectricDependencyDir").orNull?.let { dir ->
                all {
                    it.systemProperty("robolectric.offline", "true")
                    it.systemProperty("robolectric.dependency.dir", dir)
                }
            }
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = true
        // API 36 is the latest Android SDK platform available on the stable SDK channel.
        // API 37 is intentionally deferred until it is published as a stable platform.
        // UseKtx is a syntax preference, not a correctness property. PluralsCandidate is
        // heuristic and this release intentionally ships an English-only string set.
        disable += setOf("OldTargetApi", "GradleDependency", "UseKtx", "PluralsCandidate")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation("com.asystemofcells:crash-recovery")
    implementation("com.asystemofcells:hyle")
    // Home screen widgets (docs/WIDGETS.md): plain RemoteViews, no dependency of its own.
    implementation("com.asystemofcells:widget-kit")

    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    // Google Play Billing Library: the one in-app product (assay_pro). Talks only to the Play Store app on the phone.
    implementation("com.android.billingclient:billing:9.2.1")
    // Billing pulls in an old androidx.fragment; the Activity Result API needs 1.3.0 or newer (lint
    // InvalidFragmentVersionForActivityResult, fatal in release). Apache-2.0.
    implementation("androidx.fragment:fragment:1.8.6")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Test-only (never linked into the app): JUnit (EPL-1.0), Robolectric (MIT), Roborazzi and
    // MockWebServer (Apache-2.0).
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.43.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.43.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-junit-rule:1.43.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
