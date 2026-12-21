pluginManagement {
    includeBuild("build-logic")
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
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "daft-fit-kmp"

include(":core:domain")
include(":core:fit")
include(":core:protocol")
include(":core:training")
include(":core:storage")
include(":core:hardware")
include(":core:sync")
include(":core:connectors")
include(":core:ai")

include(":ui:designsystem")
include(":ui:charts")
include(":ui:maps")

include(":feature:ride")
include(":feature:training")
include(":feature:analysis")
include(":feature:social")
include(":feature:devices")
include(":feature:settings")

include(":app:shared")
include(":app:android")
include(":app:desktop")
