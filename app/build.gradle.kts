plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

fun quoted(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

val spotifyClientId =
    (project.findProperty("pixeltunes.spotifyClientId") as String?) ?: System.getenv("SPOTIFY_CLIENT_ID") ?: ""
val spotifyClientSecret =
    (project.findProperty("pixeltunes.spotifyClientSecret") as String?) ?: System.getenv("SPOTIFY_CLIENT_SECRET") ?: ""
val pipedInstances =
    (project.findProperty("pixeltunes.pipedInstances") as String?) ?: System.getenv("PIPED_INSTANCES") ?: ""

android {
    namespace = "com.pixeltunes"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.pixeltunes"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "0.2.0"

        buildConfigField("String", "SPOTIFY_CLIENT_ID", quoted(spotifyClientId))
        buildConfigField("String", "SPOTIFY_CLIENT_SECRET", quoted(spotifyClientSecret))
        buildConfigField("String", "PIPED_INSTANCES", quoted(pipedInstances))
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += "-opt-in=androidx.media3.common.util.UnstableApi"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.coil.compose)
    implementation(libs.coroutines.android)
}
