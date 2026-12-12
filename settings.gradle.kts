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
rootProject.name = "Pointify"
include(":app")
if (providers.gradleProperty("pointifyPreview").orNull == "true") {
    include(":community-feature", ":community-feature:firebase-adapter")
}
