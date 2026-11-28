import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Laptop-side tooling (never shipped): historical data download, backtest + walk-forward calibration,
// gold-set evaluation with the same Gemma model via LiteRT-LM's JVM build.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

application {
    mainClass.set("dev.bullskanr.tools.MainKt")
    applicationDefaultJvmArgs = listOf("-Xmx1500m")
}

dependencies {
    implementation(project(":core"))
    implementation(libs.coroutines.core)
    implementation(libs.okhttp)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.junit)
}

tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
    standardInput = System.`in`
}
