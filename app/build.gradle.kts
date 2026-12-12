import java.util.Properties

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
            implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.7.1")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
            implementation("io.ktor:ktor-client-core:3.3.3")
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.10.1")
            implementation("androidx.camera:camera-camera2:1.5.3")
            implementation("androidx.camera:camera-lifecycle:1.5.3")
            implementation("androidx.camera:camera-video:1.5.3")
            implementation("androidx.camera:camera-view:1.5.3")
            implementation("androidx.camera.media3:media3-effect:1.0.0-alpha04")
            implementation("androidx.media3:media3-effect:1.8.0")
            implementation("androidx.media3:media3-transformer:1.8.0")
            implementation("com.mapbox.maps:android-ndk27:11.26.0")
            implementation("com.mapbox.navigationcore:navigation-ndk27:3.26.0")
            implementation("com.mapbox.navigationcore:voice-ndk27:3.26.0")
            implementation("io.ktor:ktor-client-okhttp:3.3.3")
        }
        iosMain.dependencies { implementation("io.ktor:ktor-client-darwin:3.3.3") }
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
        versionCode = providers.gradleProperty("togetherVersionCode").map(String::toInt).orElse(58).get()
        versionName = providers.gradleProperty("togetherVersionName").orElse("1.3.54").get()
        resValue("string", "update_manifest_url", providers.gradleProperty("togetherUpdateManifestUrl").orElse("").get())
        val mapboxToken = providers.environmentVariable("MAPBOX_PUBLIC_TOKEN").orNull
            ?: rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use {
                Properties().apply { load(it) }.getProperty("mapbox.publicToken")
            }.orEmpty()
        require(mapboxToken.isEmpty() || mapboxToken.matches(Regex("pk\\.[A-Za-z0-9._-]+"))) {
            "Mapbox requires a public pk. token."
        }
        resValue("string", "mapbox_public_token", mapboxToken)
    }
    packaging {
        jniLibs.useLegacyPackaging = true
    }
    buildTypes {
        release {
            resValue(
                "string",
                "update_manifest_url",
                providers.gradleProperty("togetherUpdateManifestUrl")
                    .orElse("https://together-mobile-android.pages.dev/update.json")
                    .get(),
            )
        }
    }
}
