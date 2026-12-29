import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// Home Assistant settings. The token is never committed: it is read from the file named by
// ha.tokenFile in local.properties (default ~/.config/lightstile/ha_token) and baked into the APK.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun prop(key: String, default: String) = localProps.getProperty(key) ?: default
val haTokenFile = file(prop("ha.tokenFile", System.getProperty("user.home") + "/.config/lightstile/ha_token"))
val haToken = if (haTokenFile.exists()) haTokenFile.readText().trim() else ""
fun quoted(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.lightstile"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lightstile"
        minSdk = 30
        targetSdk = 35
        versionCode = 10
        versionName = "0.8"

        // Tried in this order; whichever answered last is tried first next time.
        buildConfigField("String", "HA_URLS", quoted(prop(
            "ha.urls",
            "http://192.168.0.10:8123,https://example.ui.nabu.casa",
        )))
        buildConfigField("String", "HA_TOKEN", quoted(haToken))
    }

    buildTypes {
        release {
            // Signed with the debug keystore via android.injected.signing.* in gradle.properties.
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
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true // LayoutRenderTest (Robolectric)
    }
}

tasks.named("preBuild") {
    doFirst {
        if (haToken.isEmpty()) throw GradleException("No Home Assistant token at $haTokenFile (see README.md)")
    }
}

dependencies {
    implementation(project(":tilehost"))
    implementation(project(":common"))
    implementation(libs.protolayout)
    implementation(libs.tiles)
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.guava)
    implementation(libs.work.runtime.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.coroutines.test)
    // LayoutRenderTest: draws the tile with the real tile renderer to app/build/render/*.png.
    testImplementation(libs.robolectric)
    // debug, not test: a test-only aar gets no R class, and the renderer needs its styles. Release APK leaves it out.
    debugImplementation(libs.tiles.renderer)
    testImplementation(libs.androidx.test.core)
}
