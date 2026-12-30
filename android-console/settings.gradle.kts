pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "assay-android-console"
include(":app")

// Shared utilities (com.asystemofcells:crash-recovery and :widget-kit), consumed as a pinned git submodule
// exactly like the rest of the constellation: Gradle substitutes the coordinate with the project
// in the included build, so no Maven registry is involved. Nothing else from that repo is used.
includeBuild("shared-libraries")

// The Hyle design system (com.asystemofcells:hyle), consumed as a pinned git submodule through a composite
// build, exactly like crash-recovery above. Owner decision 2026-12-02: the console uses Hyle's theme tokens and
// components (this reverses the earlier "do not add the Hyle submodule" rule).
includeBuild("hyle-design-system")
