pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// AGP 8.9.2 bundles D8/R8 8.9.35, which emits invalid DEX for ChatScreenKt (VerifyError at class load).
// Remove this pin once AGP ships R8 >= 8.13.19.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("com.android.tools:r8:8.13.19")
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Grawd"
include(":app")
