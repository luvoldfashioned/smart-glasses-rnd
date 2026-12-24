plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val serverUrl = providers.environmentVariable("SSUDAM_ANDROID_SERVER_URL")
    .orElse("http://localhost:8000").get()
val supabaseUrl = providers.environmentVariable("SSUDAM_SUPABASE_URL").orElse("").get()
val publishableKey = providers.environmentVariable("SSUDAM_SUPABASE_PUBLISHABLE_KEY").orElse("").get()
require((supabaseUrl.isBlank() && publishableKey.isBlank()) ||
    (supabaseUrl.startsWith("https://") && publishableKey.startsWith("sb_publishable_"))) {
    "For authenticated builds, set the HTTPS Supabase URL and publishable key."
}
require(serverUrl.startsWith("https://") || serverUrl.matches(Regex("http://localhost:[0-9]+"))) {
    "Use an HTTPS backend or an ADB-reversed localhost port."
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
        applicationId = "com.example.smartglassescompanion"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        resValue("string", "app_display_name", "쓰담")
        buildConfigField("String", "SSUDAM_SERVER_URL", buildConfigString(serverUrl))
        buildConfigField("String", "SSUDAM_SUPABASE_URL", buildConfigString(supabaseUrl))
        buildConfigField("String", "SSUDAM_SUPABASE_PUBLISHABLE_KEY", buildConfigString(publishableKey))
    }
    buildTypes {
        debug {
            if (supabaseUrl.isNotBlank()) {
                applicationIdSuffix = ".authcheck"
                resValue("string", "app_display_name", "쓰담 로그인 시험")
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
