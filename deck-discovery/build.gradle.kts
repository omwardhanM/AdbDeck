plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":deck-core"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}
