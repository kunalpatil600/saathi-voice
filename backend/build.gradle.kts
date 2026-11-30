plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktor)
}

group = "com.saathi"
version = "0.1.0"

application {
    mainClass.set("com.saathi.backend.ApplicationKt")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// `./gradlew :backend:run --args="create-user ..."` reads the password from stdin.
tasks.named<JavaExec>("run") {
    standardInput = System.`in`
    // Read .env (repository root) fresh on every run. Without this the server inherits the Gradle daemon's
    // environment, which can be stale (e.g. a key added to .env after the daemon started).
    doFirst {
        val envFile = rootProject.file(".env")
        if (envFile.exists()) {
            envFile.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && '=' in it }
                .forEach { line ->
                    val (key, value) = line.split("=", limit = 2).map { it.trim() }
                    if (value.isNotEmpty()) environment(key, value)
                }
        }
    }
}

dependencies {
    implementation(project(":protocol"))
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.websockets)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.server.call.logging)
    implementation(libs.ktor.serialization.json)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.content.negotiation)
    implementation(libs.ktor.server.auth.jwt)
    implementation(libs.ktor.server.rate.limit)
    implementation(libs.coroutines.core)
    implementation(libs.logback)
    implementation(libs.argon2)
    implementation(libs.postgresql)
    implementation(libs.hikari)
    implementation(libs.flyway.core)
    implementation(libs.flyway.postgresql)
    implementation(libs.anthropic.java)

    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
}
