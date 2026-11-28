import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin: scoring engine, scorers, parsers, prompts, taggers (via the LlmEngine interface) and the
// versioned scoring config. Shared by the Android app, the gold-set evaluator and the laptop backtest.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.serialization.json)
    api(libs.coroutines.core)
    // Hosted OpenAI-compatible engine (OkHttp runs on both Android and the JVM tools).
    api(libs.okhttp)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.junit)
}

tasks.withType<Test>().configureEach {
    // -Dsnapshots.update=true regenerates golden snapshots (review the diff!)
    systemProperty("snapshots.update", System.getProperty("snapshots.update") ?: "false")
}
