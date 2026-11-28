plugins {
    // Gives the root project a `check` task, so `./gradlew check` also runs spotlessCheck.
    base
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.spotless)
}

// One formatter for humans and agents: ktlint (rules in .editorconfig) plus the Compose rule set.
// `./gradlew spotlessApply` formats everything; `spotlessCheck` runs as part of `check`.
spotless {
    val ktlintVersion = libs.versions.ktlint.get()
    val composeRules =
        libs.compose.rules.ktlint
            .get()
            .toString()
    kotlin {
        target("**/*.kt")
        targetExclude("**/build/**", "**/.gradle/**", "**/.kotlin/**")
        ktlint(ktlintVersion)
            .setEditorConfigPath(rootProject.file(".editorconfig"))
            .customRuleSets(listOf(composeRules))
    }
    kotlinGradle {
        target("**/*.gradle.kts")
        targetExclude("**/build/**", "**/.gradle/**")
        ktlint(ktlintVersion).setEditorConfigPath(rootProject.file(".editorconfig"))
    }
    format("misc") {
        target("**/*.md", "**/*.toml", "**/*.xml", "**/*.pro", ".gitignore", ".editorconfig")
        targetExclude("**/build/**", "**/.gradle/**", "**/.idea/**", "data/**", "app/schemas/**")
        trimTrailingWhitespace()
        endWithNewline()
    }
}
