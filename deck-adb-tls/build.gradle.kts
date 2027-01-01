plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":deck-core"))
    api(project(":deck-tls"))
    api(project(":deck-adb"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.conscrypt.openjdk.uber)
}

tasks.test {
    jvmArgs("--add-opens=java.base/java.net=ALL-UNNAMED")
}
