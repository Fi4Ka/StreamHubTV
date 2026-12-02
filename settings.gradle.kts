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

rootProject.name = "StreamHubTV"

include(":core:domain")
include(":core:storage")
include(":core:network")
include(":core:player")
include(":core:emotes")
include(":core:chat-ui")
include(":provider:vkvideo")
include(":provider:twitch")
include(":provider:kick")
include(":feature:companion")
include(":app-tv")
