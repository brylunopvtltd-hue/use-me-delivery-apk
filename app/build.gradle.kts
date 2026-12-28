plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val supabaseUrl = providers.gradleProperty("supabaseUrl")
    .orElse(providers.environmentVariable("USEME_SUPABASE_URL"))
    .orElse("https://uejnjznuzkwlmmqqvkma.supabase.co")
    .get()
val supabasePublishableKey = providers.gradleProperty("supabasePublishableKey")
    .orElse(providers.environmentVariable("USEME_SUPABASE_PUBLISHABLE_KEY"))
    .orElse("")
    .get()

fun String.asBuildConfigLiteral(): String =
    "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "lk.useme.superapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "lk.useme.superapp"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"
        buildConfigField("String", "SUPABASE_URL", supabaseUrl.asBuildConfigLiteral())
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", supabasePublishableKey.asBuildConfigLiteral())
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("io.coil-kt:coil-compose:2.7.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
