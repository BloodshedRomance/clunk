import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

// The release key lives outside the project, so it can never be committed. Without it, release builds come out unsigned.
val releaseKey = file("${System.getProperty("user.home")}/Android/keys/clunk-release.properties").takeIf { it.exists() }
    ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

android {
    namespace = "dev.obdash"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "dev.obdash"
        minSdk = 31
        targetSdk = 37
        versionCode = 20
        versionName = "0.5.2-beta"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        releaseKey?.let { k -> create("release") {
            storeFile = file(k.getProperty("storeFile")); storePassword = k.getProperty("storePassword")
            keyAlias = k.getProperty("keyAlias"); keyPassword = k.getProperty("keyPassword")
        } }
    }
    buildTypes {
        // A log server at home usually has no certificate, so the GitHub version may use plain http. The Play version may not.
        debug { buildConfigField("boolean", "PLAIN_HTTP", "true") }
        release { signingConfig = signingConfigs.findByName("release"); buildConfigField("boolean", "PLAIN_HTTP", "false") }
    }
    // Two car screens from the same code: "dials" draws whole dashboards, "tiles" uses Google's grid and is the one for the public.
    flavorDimensions += "car"
    productFlavors { create("dials") { dimension = "car"; isDefault = true }; create("tiles") { dimension = "car" } }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions { unitTests { isIncludeAndroidResources = true } }
    lint { abortOnError = true; checkReleaseBuilds = false }
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(project(":shared"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-process:2.11.1")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.car.app:app:1.8.0")
    implementation("androidx.car.app:app-projected:1.8.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("androidx.car.app:app-testing:1.8.0")

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}

// Every version has its own package name, so they install side by side. The GitHub version keeps dev.obdash.
androidComponents { onVariants { v ->
    val tiles = v.flavorName == "tiles"
    if (v.buildType == "release") v.applicationId.set("com.bloodshedromance.clunk" + if (tiles) "" else ".dials")
    else if (tiles) v.applicationId.set("dev.obdash.tiles")
} }
