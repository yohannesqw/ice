pluginManagement {
    repositories {
        // Local mirror first so the build also works fully offline
        // (populated by fetch-dependencies.py); remote repos remain as fallback.
        maven { url = uri("../local-maven") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("../local-maven") }
        google()
        mavenCentral()
    }
}
rootProject.name = "ICE"
include(":app")
