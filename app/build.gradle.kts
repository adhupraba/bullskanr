import org.gradle.api.GradleException
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val releaseSigningProps: Map<String, String>? =
    run {
        val envKeys =
            listOf(
                "SIGNING_KEYSTORE_PATH",
                "SIGNING_KEYSTORE_PASSWORD",
                "SIGNING_KEY_ALIAS",
                "SIGNING_KEY_PASSWORD",
            )
        val envValues = envKeys.associateWith { System.getenv(it)?.trim()?.takeIf { v -> v.isNotEmpty() } }
        if (envValues.values.any { it != null }) {
            val missing = envValues.filterValues { it == null }.keys
            if (missing.isNotEmpty()) {
                throw GradleException("Incomplete release signing env vars; missing: ${missing.joinToString()}")
            }
            mapOf(
                "storeFile" to envValues.getValue("SIGNING_KEYSTORE_PATH")!!,
                "storePassword" to envValues.getValue("SIGNING_KEYSTORE_PASSWORD")!!,
                "keyAlias" to envValues.getValue("SIGNING_KEY_ALIAS")!!,
                "keyPassword" to envValues.getValue("SIGNING_KEY_PASSWORD")!!,
            )
        } else {
            val propsFile = rootProject.file("keystore.properties")
            if (!propsFile.isFile) {
                null
            } else {
                val props = Properties().apply { propsFile.inputStream().use(::load) }
                val fileKeys = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
                val fileValues = fileKeys.associateWith { props.getProperty(it)?.trim()?.takeIf { v -> v.isNotEmpty() } }
                val missing = fileValues.filterValues { it == null }.keys
                if (missing.isNotEmpty()) {
                    throw GradleException("Incomplete keystore.properties; missing: ${missing.joinToString()}")
                }
                fileValues.mapValues { (_, v) -> v!! }
            }
        }
    }

val allowDebugSigning = findProperty("allowDebugSigning")?.toString()?.toBooleanStrictOrNull() == true

val appVersionCode =
    (findProperty("versionCode") ?: findProperty("APP_VERSION_CODE"))
        ?.toString()
        ?.trim()
        ?.toIntOrNull()
        ?: throw GradleException("APP_VERSION_CODE must be set to a positive integer in gradle.properties")

val appVersionName =
    (findProperty("versionName") ?: findProperty("APP_VERSION_NAME"))
        ?.toString()
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: throw GradleException("APP_VERSION_NAME must be set in gradle.properties")

android {
    namespace = "dev.bullskanr"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.bullskanr"
        minSdk = 33
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
    }

    androidResources {
        localeFilters += "en"
    }

    dependenciesInfo {
        // Do not embed Google Play encrypted dependency metadata in public GitHub release APKs.
        includeInApk = false
        includeInBundle = false
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        if (releaseSigningProps != null) {
            create("release") {
                val ks = file(releaseSigningProps.getValue("storeFile"))
                if (!ks.isFile) {
                    throw GradleException("Release keystore not found: ${ks.path}")
                }
                storeFile = ks
                storePassword = releaseSigningProps.getValue("storePassword")
                keyAlias = releaseSigningProps.getValue("keyAlias")
                keyPassword = releaseSigningProps.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // R8 + resource shrinking: Compose is far smoother in an optimised, non-debuggable build.
            isMinifyEnabled = true
            isShrinkResources = true
            vcsInfo { include = false }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig =
                when {
                    releaseSigningProps != null -> signingConfigs.getByName("release")
                    allowDebugSigning -> signingConfigs.getByName("debug")
                    else -> null
                }
        }
        // Release without R8, used only by scripts/baseline-profile.sh: the recorded profile then has readable class
        // names, and R8 maps them onto the minified release build. Same id and key, so it installs over the app.
        create("profiling") {
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            matchingFallbacks += "release"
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

    packaging {
        // Compress native libs and DEX so GitHub Release APKs stay ~10-12 MB per ABI.
        jniLibs {
            useLegacyPackaging = true
            // litertlm-android supports only arm64-v8a and x86_64; drop partial 32-bit libs from universal APKs.
            excludes += setOf("lib/armeabi-v7a/**", "lib/x86/**")
        }
        dex { useLegacyPackaging = true }
        resources {
            excludes +=
                setOf(
                    "DebugProbesKt.bin",
                    "META-INF/*.version",
                    "META-INF/version-control-info.textproto",
                    "ai-delivery.properties",
                    "asset-delivery.properties",
                    "core-common.properties",
                    "play-services-basement.properties",
                    "play-services-tasks.properties",
                    "kotlin/*.kotlin_builtins",
                    "kotlin/**/*.kotlin_builtins",
                )
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose_stability.conf"))
}

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.core.ktx)

    implementation(libs.litertlm.android) {
        // Kotlin reflection tool-calling and Play AI Delivery are unused; BullSkanr downloads local .litertlm files.
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-reflect")
        exclude(group = "com.google.android.play", module = "ai-delivery")
        exclude(group = "com.google.android.play", module = "asset-delivery")
        exclude(group = "com.google.android.gms", module = "play-services-basement")
        exclude(group = "com.google.android.gms", module = "play-services-tasks")
    }
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.work.runtime.ktx)
    // Installs the baseline profiles shipped by Compose/AndroidX so hot paths are AOT-compiled.
    implementation(libs.profileinstaller)

    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.junit)
}
