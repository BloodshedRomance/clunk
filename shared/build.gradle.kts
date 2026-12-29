plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/** Everything both apps share: talking to the adapter, sensors, page layouts and drawing the gauges. */
kotlin {
    android {
        namespace = "dev.obdash.shared"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = 31
        compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }
    }
    iosArm64(); iosSimulatorArm64()
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
        }
        // The version Compose for iOS uses.
        iosMain.dependencies { implementation("org.jetbrains.skiko:skiko:0.156.1") }
    }
}
