pluginManagement {
    repositories {
        google()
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

rootProject.name = "StoryAnalyser"


include(":core:model")
include(":core:io")
include(":parser:api")
include(":parser:renpy")
include(":parser:rpgmaker")
include(":parser:book")
include(":domain")
include(":data")
include(":app")
