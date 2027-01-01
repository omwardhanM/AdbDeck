plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":deck-core"))
    api(project(":deck-adb"))
    api(project(":deck-discovery"))
    api(project(":deck-registry"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}
