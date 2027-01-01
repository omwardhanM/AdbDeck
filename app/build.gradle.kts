import com.android.build.api.variant.FilterConfiguration
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use(::load)
}

val ksPath: String? = System.getenv("ADBDECK_KEYSTORE_PATH") ?: keystoreProps.getProperty("storeFile")
val ksPass: String? = System.getenv("ADBDECK_KEYSTORE_PASSWORD") ?: keystoreProps.getProperty("storePassword")
val ksAlias: String? = System.getenv("ADBDECK_KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias")
val ksKeyPass: String? = System.getenv("ADBDECK_KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword")
val hasReleaseSigning = !ksPath.isNullOrBlank() &&
    !ksPass.isNullOrBlank() &&
    !ksAlias.isNullOrBlank() &&
    !ksKeyPass.isNullOrBlank()

val baseVersionCode = 2

android {
    namespace = "io.github.omwardhanm.adbdeck"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.omwardhanm.adbdeck"
        minSdk = 24
        targetSdk = 36
        versionCode = baseVersionCode
        versionName = "1.0.1"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(ksPath!!)
                storePassword = ksPass
                keyAlias = ksAlias
                keyPassword = ksKeyPass
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfigs.findByName("release")?.let { signingConfig = it }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            )
        }
    }

    lint {
        abortOnError = false
    }
}

val abiCodes = mapOf(
    "armeabi-v7a" to 1,
    "x86_64" to 2,
    "arm64-v8a" to 3
)

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.find { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
            val offset = (abiCodes[abi] ?: 0) * 1000
            output.versionCode.set(offset + baseVersionCode)
        }
    }
}

dependencies {
    implementation(project(":deck-android"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)

    testImplementation(libs.junit)
}
