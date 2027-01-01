plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("com.adbdeck.cli.MainKt")
    applicationDefaultJvmArgs = listOf("--add-opens=java.base/java.net=ALL-UNNAMED")
}

tasks.named<JavaExec>("run") {
    standardInput = System.`in`
}

dependencies {
    implementation(project(":deck-engine"))
    implementation(project(":deck-tls"))
    implementation(project(":deck-atv-v2"))
    implementation(project(":deck-adb-tls"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.conscrypt.openjdk.uber)
}
