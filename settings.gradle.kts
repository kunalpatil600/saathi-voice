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

rootProject.name = "saathi"

// Shared wire protocol between the app and the backend (pure Kotlin/JVM).
include(":protocol")
// Kotlin + Ktor backend: sessions, Maya agent, Sarvam speech.
include(":backend")
// Saathi Android app (Kotlin + Jetpack Compose). Skipped where there is no Android SDK, e.g. the Docker
// build of the backend: SAATHI_SKIP_ANDROID=true.
if (providers.environmentVariable("SAATHI_SKIP_ANDROID").orNull != "true") {
    include(":android")
}
