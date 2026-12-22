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

rootProject.name = "headswap"
include(":app")
// Свисток: Android-стик в USB ГУ, гонит AOA-поток по Wi-Fi на телефон с Headswap
include(":dongle")
