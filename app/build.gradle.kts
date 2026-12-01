plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

/** The checked-out commit, "+" if there are uncommitted changes; for the About screen. */
/**
 * The OpenStreetMap tile server to stream from (see server/ and data/TileServer.kt), from
 * local.properties so a private address stays out of the repo: valk.tileServer=http://host:port.
 * A bare LAN name (e.g. one that resolves both on home Wi-Fi and through Tailscale MagicDNS) is
 * usually plain http; cleartext is then allowed for that one host only (see tileServerNetConfig).
 */
fun tileServer(): String = rootProject.file("local.properties").takeIf { it.exists() }
    ?.readLines()?.firstOrNull { it.startsWith("valk.tileServer=") }?.substringAfter("=")?.trim()?.trimEnd('/') ?: ""

/** Network security config allowing cleartext to the tile server host only, and only if it's http. */
val tileServerNetConfig: Provider<Directory> = layout.buildDirectory.dir("generated/res/netconfig")
fun writeNetConfig() {
    val url = tileServer()
    val host = if (url.startsWith("http://")) url.removePrefix("http://").substringBefore('/').substringBefore(':') else null
    val domain = host?.let { "<domain-config cleartextTrafficPermitted=\"true\"><domain includeSubdomains=\"false\">$it</domain></domain-config>" } ?: ""
    val f = tileServerNetConfig.get().file("xml/network_security_config.xml").asFile
    f.parentFile.mkdirs()
    f.writeText("""<?xml version="1.0" encoding="utf-8"?>
        |<network-security-config>
        |    <base-config cleartextTrafficPermitted="false" />
        |    $domain
        |</network-security-config>
        |""".trimMargin())
}
writeNetConfig()

fun gitDescribe(): String = try {
    fun git(vararg args: String) = ProcessBuilder("git", *args).directory(rootDir).redirectErrorStream(true)
        .start().run { inputStream.bufferedReader().readText().trim().also { waitFor() } }
    git("rev-parse", "--short", "HEAD") + if (git("status", "--porcelain").isNotEmpty()) "+" else ""
} catch (e: Exception) { "unknown" }

android {
    namespace = "io.github.palatown.valk"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.palatown.valk"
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
    sourceSets["main"].res.srcDir(tileServerNetConfig)
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // A real XmlPullParser for parsing GPX in unit tests; android.jar only has stubs.
    testImplementation("net.sf.kxml:kxml2:2.3.0")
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
