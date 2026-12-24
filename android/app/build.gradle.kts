plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePath = System.getenv("ANDROID_KEYSTORE_PATH")?.trim()
val keystorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")?.trim()
val keyAliasName = System.getenv("ANDROID_KEY_ALIAS")?.trim()
val keyPasswordVal = System.getenv("ANDROID_KEY_PASSWORD")?.trim()
val hasReleaseSigning = !keystorePath.isNullOrBlank() &&
    !keystorePassword.isNullOrBlank() &&
    !keyAliasName.isNullOrBlank() &&
    !keyPasswordVal.isNullOrBlank()
val allowDebugReleaseSigning = (project.findProperty("allowDebugReleaseSigning")?.toString()?.trim())
    .equals("true", ignoreCase = true)

android {
    namespace = "com.tiktokstreakbot"
    compileSdk = 35

    val rawVersionName = (System.getenv("APP_VERSION_NAME") ?: "1.6.2")
        .trim()
        .removePrefix("v")
        .removePrefix("V")
        .ifEmpty { "1.6.2" }
    val versionParts = rawVersionName.substringBefore("-").split(".").mapNotNull { it.toIntOrNull() }
    val computedVersionCode = if (versionParts.isNotEmpty()) {
        val major = versionParts.getOrElse(0) { 1 }
        val minor = versionParts.getOrElse(1) { 0 }
        val patch = versionParts.getOrElse(2) { 0 }
        (major * 10000 + minor * 100 + patch).coerceAtLeast(1)
    } else {
        10602
    }

    defaultConfig {
        applicationId = "com.tiktokstreakbot"
        minSdk = 26
        targetSdk = 35
        versionCode = computedVersionCode
        versionName = rawVersionName
    }

    flavorDimensions += "edition"
    productFlavors {
        create("single") {
            dimension = "edition"
            applicationId = "com.tiktokstreakbot"
            buildConfigField("boolean", "IS_MULTI_ACCOUNT", "false")
            buildConfigField("String", "ANDROID_ASSET_NAME", "\"TikTokStreakBot-android.apk\"")
        }
        create("multi") {
            dimension = "edition"
            applicationId = "com.tiktokstreakbot.multi"
            buildConfigField("boolean", "IS_MULTI_ACCOUNT", "true")
            buildConfigField("String", "ANDROID_ASSET_NAME", "\"TikTokStreakBot-multi-android.apk\"")
        }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasName
                keyPassword = keyPasswordVal
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            } else if (allowDebugReleaseSigning) {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

gradle.taskGraph.whenReady {
    val wantsReleaseBuild = allTasks.any { task ->
        val lower = task.name.lowercase()
        (lower.startsWith("assemble") || lower.startsWith("bundle") || lower.startsWith("package") || lower.startsWith("sign")) &&
            lower.endsWith("release")
    }
    if (wantsReleaseBuild && !hasReleaseSigning && !allowDebugReleaseSigning) {
        throw org.gradle.api.GradleException(
            "Release signing credentials (ANDROID_KEYSTORE_PATH, ANDROID_KEYSTORE_PASSWORD, " +
                "ANDROID_KEY_ALIAS, ANDROID_KEY_PASSWORD) are required for release builds. " +
                "Pass -PallowDebugReleaseSigning=true only for local debug-signed release testing."
        )
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.json:json:20240303")
}
