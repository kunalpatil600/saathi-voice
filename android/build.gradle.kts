import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * Backend base URL, per machine: `saathi.apiBaseUrl` in the root `local.properties` (not in git), or
 * `-Psaathi.apiBaseUrl=...`. A real phone over USB: `http://127.0.0.1:8080` with `adb reverse tcp:8080 tcp:8080`.
 * Default: the emulator's view of the host.
 */
val apiBaseUrl: String = (findProperty("saathi.apiBaseUrl") as String?)
    ?: rootProject.file("local.properties").takeIf { it.exists() }?.let { file ->
        Properties().apply { file.inputStream().use { load(it) } }.getProperty("saathi.apiBaseUrl")
    }
    ?: "http://10.0.2.2:8080"

android {
    namespace = "com.saathi.app"
    compileSdk = 37 // required by the Compose BOM in use; targetSdk stays 36

    defaultConfig {
        applicationId = "com.saathi.app"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")

        // Native wake-word engine: phones (arm64 + 32-bit arm for low-cost devices) and the x86_64 emulator.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

/** On-device "Hey Maya" engine and model, downloaded by tools/fetch-wake-word.sh (not kept in git). */
val sherpaAar = file("libs/sherpa-onnx-2.0.1.aar")
val checkWakeWordFiles by tasks.registering {
    val required = listOf(sherpaAar, file("src/main/assets/kws/encoder.int8.onnx"), file("src/main/assets/kws/tokens.txt"))
    doLast {
        val missing = required.filterNot { it.exists() }
        if (missing.isNotEmpty()) {
            throw GradleException("Wake-word files missing (${missing.joinToString { it.name }}). Run: tools/fetch-wake-word.sh")
        }
    }
}
tasks.named("preBuild") { dependsOn(checkWakeWordFiles) }

dependencies {
    implementation(project(":protocol"))
    implementation(files(sherpaAar))

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.test)
}
