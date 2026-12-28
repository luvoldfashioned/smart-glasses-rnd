plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appId = providers.environmentVariable("SSUDAM_ANDROID_APP_ID")
    .orElse("com.example.smartglassescompanion").get()
val appVersionCode = providers.environmentVariable("SSUDAM_ANDROID_VERSION_CODE")
    .orElse("1").get().toIntOrNull()
    ?: error("SSUDAM_ANDROID_VERSION_CODE must be a positive integer.")
val appVersionName = providers.environmentVariable("SSUDAM_ANDROID_VERSION_NAME")
    .orElse("0.1").get()
val serverUrl = providers.environmentVariable("SSUDAM_ANDROID_SERVER_URL")
    .orElse("http://localhost:8000").get()
val supabaseUrl = providers.environmentVariable("SSUDAM_SUPABASE_URL").orElse("").get()
val publishableKey = providers.environmentVariable("SSUDAM_SUPABASE_PUBLISHABLE_KEY").orElse("").get()
val releaseStoreFile = providers.environmentVariable("SSUDAM_RELEASE_STORE_FILE").orElse("").get()
val releaseStorePassword = providers.environmentVariable("SSUDAM_RELEASE_STORE_PASSWORD").orElse("").get()
val releaseKeyAlias = providers.environmentVariable("SSUDAM_RELEASE_KEY_ALIAS").orElse("").get()
val releaseKeyPassword = providers.environmentVariable("SSUDAM_RELEASE_KEY_PASSWORD").orElse("").get()
val hasReleaseSigning = releaseStoreFile.isNotBlank() && releaseStorePassword.isNotBlank() &&
    releaseKeyAlias.isNotBlank() && releaseKeyPassword.isNotBlank()
val isReleaseBuildRequested = gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }

require(appVersionCode >= 1) {
    "SSUDAM_ANDROID_VERSION_CODE must be a positive integer."
}
require((supabaseUrl.isBlank() && publishableKey.isBlank()) ||
    (supabaseUrl.startsWith("https://") && publishableKey.startsWith("sb_publishable_"))) {
    "For authenticated builds, set the HTTPS Supabase URL and publishable key."
}
require(serverUrl.startsWith("https://") || serverUrl.matches(Regex("http://localhost:[0-9]+"))) {
    "Use an HTTPS backend or an ADB-reversed localhost port."
}
if (isReleaseBuildRequested) {
    require(!appId.startsWith("com.example.")) {
        "Set SSUDAM_ANDROID_APP_ID to a non-example package ID for release builds."
    }
    require(serverUrl.startsWith("https://")) {
        "Release builds require an HTTPS SSUDAM_ANDROID_SERVER_URL."
    }
    require(supabaseUrl.isNotBlank() && publishableKey.isNotBlank()) {
        "Release builds require SSUDAM_SUPABASE_URL and SSUDAM_SUPABASE_PUBLISHABLE_KEY."
    }
    require(hasReleaseSigning && file(releaseStoreFile).isFile) {
        "Release builds require SSUDAM_RELEASE_STORE_FILE/PASSWORD/KEY_ALIAS/KEY_PASSWORD."
    }
}

fun buildConfigString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.example.smartglassescompanion"
    compileSdk = 36
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    defaultConfig {
        applicationId = appId
        minSdk = 24
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        resValue("string", "app_display_name", "쓰담")
        buildConfigField("String", "SSUDAM_SERVER_URL", buildConfigString(serverUrl))
        buildConfigField("String", "SSUDAM_SUPABASE_URL", buildConfigString(supabaseUrl))
        buildConfigField("String", "SSUDAM_SUPABASE_PUBLISHABLE_KEY", buildConfigString(publishableKey))
    }
    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }
    buildTypes {
        debug {
            if (supabaseUrl.isNotBlank()) {
                applicationIdSuffix = ".authcheck"
            }
        }
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

dependencies {
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.08.00"))
    implementation("androidx.compose.material3:material3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
