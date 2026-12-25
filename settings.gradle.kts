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
        maven(url = "https://www.jitpack.io")
    }
}
rootProject.name = "yuri-extensions"
include(":src:ar:yurimoonsub")
include(":src:ar:nijitranslations")
include(":src:ar:yurivan")
include(":src:ar:rocksmanga")
