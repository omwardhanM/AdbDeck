plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.adbdeck.android"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
    }
}

dependencies {
    api(project(":deck-core"))
    api(project(":deck-tls"))
    api(project(":deck-adb"))
    api(project(":deck-atv-v2"))
    api(project(":deck-adb-tls"))
    api(project(":deck-engine"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.conscrypt.android)
}
