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

// Surface build failures as GitHub Actions annotations so they are
// visible on the run page without needing log access.
gradle.buildFinished { result ->
    result.failure?.let { error ->
        val detail = generateSequence(error) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" | ")
            .replace("\n", " ")
            .take(900)
        println("::error title=Gradle build failure::$detail")
    }
}
