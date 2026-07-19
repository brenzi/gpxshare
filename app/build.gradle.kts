import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Google Maps API key used to resolve place-ID-only links via the Places API.
// Kept out of source control: set `MAPS_API_KEY=...` in local.properties.
// Empty string when unset, in which case that resolution path is disabled.
val mapsApiKey: String = Properties().apply {
    val lp = rootProject.file("local.properties")
    if (lp.exists()) lp.inputStream().use { load(it) }
}.getProperty("MAPS_API_KEY", "").trim()

android {
    namespace = "ch.brenzi.gpxshare"
    compileSdk = 34

    defaultConfig {
        applicationId = "ch.brenzi.gpxshare"
        minSdk = 26
        targetSdk = 34
        versionCode = 11
        versionName = "1.1"

        // Compile-time stamp shown in the app footer so you can tell at a glance
        // which build a given profile is actually running. Re-evaluated on every
        // Gradle configuration, i.e. every build.
        val buildTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
            .format(Date())
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
        buildConfigField("String", "MAPS_API_KEY", "\"$mapsApiKey\"")
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
}
