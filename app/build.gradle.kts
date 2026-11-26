plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

/** The checked-out commit, "+" if there are uncommitted changes; for the About screen. */
/**
 * The OpenStreetMap tile server to stream from (see server/ and data/TileServer.kt), from
 * local.properties so a private address stays out of the repo: valk.tileServer=https://host:port
 */
fun tileServer(): String = rootProject.file("local.properties").takeIf { it.exists() }
    ?.readLines()?.firstOrNull { it.startsWith("valk.tileServer=") }?.substringAfter("=")?.trim()?.trimEnd('/') ?: ""

fun gitDescribe(): String = try {
    fun git(vararg args: String) = ProcessBuilder("git", *args).directory(rootDir).redirectErrorStream(true)
        .start().run { inputStream.bufferedReader().readText().trim().also { waitFor() } }
    git("rev-parse", "--short", "HEAD") + if (git("status", "--porcelain").isNotEmpty()) "+" else ""
} catch (e: Exception) { "unknown" }

android {
    namespace = "com.dirkraft.valk"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dirkraft.valk"
        // Pixel 8 first: ships with Android 14 (API 34)
        minSdk = 34
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") } // Pixel 8 + emulator
        buildConfigField("long", "BUILD_TIME", "${System.currentTimeMillis()}L")
        buildConfigField("String", "GIT_COMMIT", "\"${gitDescribe()}\"")
        buildConfigField("String", "TILE_SERVER", "\"${tileServer()}\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    // The world map is read in place by offset, so keep it uncompressed in the APK.
    androidResources { noCompress += "pmtiles" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("androidx.room:room-runtime:2.7.1")
    implementation("androidx.room:room-ktx:2.7.1")
    ksp("androidx.room:room-compiler:2.7.1")

    implementation("org.maplibre.gl:android-sdk-opengl:13.7.1")
    // MapLibre's own HTTP client; we hand it one that serves elevation tiles from our store.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Offline map downloads run in the background.
    implementation("androidx.work:work-runtime-ktx:2.10.0")
}
