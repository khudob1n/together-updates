plugins {
    kotlin("multiplatform") version "2.2.21"
    id("com.android.application") version "8.10.1"
    id("org.jetbrains.compose") version "1.9.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

kotlin {
    androidTarget()
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "TogetherKit"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.components.resources)
            implementation(compose.ui)
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.9.0")
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.10.1")
        }
    }
}

compose.resources {
    packageOfResClass = "together.resources"
}

android {
    namespace = "together"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.together.mobile"
        minSdk = 24
        targetSdk = 35
        versionCode = providers.gradleProperty("togetherVersionCode").map(String::toInt).orElse(3).get()
        versionName = providers.gradleProperty("togetherVersionName").orElse("1.2.0").get()
        resValue("string", "update_manifest_url", providers.gradleProperty("togetherUpdateManifestUrl").orElse("").get())
    }
    buildTypes {
        release {
            resValue(
                "string",
                "update_manifest_url",
                providers.gradleProperty("togetherUpdateManifestUrl")
                    .orElse("https://github.com/khudob1n/together-updates/releases/latest/download/update.json")
                    .get(),
            )
        }
    }
}
