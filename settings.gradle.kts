pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "AdbDeck"

include(":deck-core")
include(":deck-tls")
include(":deck-adb")
include(":deck-atv-v2")
include(":deck-adb-tls")
include(":deck-discovery")
include(":deck-registry")
include(":deck-engine")
include(":deck-android")
include(":deck-cli")
include(":app")
