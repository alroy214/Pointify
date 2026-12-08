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

// Keep the optional Community experiment out of ordinary builds.
if (providers.gradleProperty("pointifyCommunityIntegration").orNull == "true") {
    require(providers.gradleProperty("pointifyPreview").orNull == "true") {
        "Community integration is Preview-only until explicitly approved."
    }
    include(":community-feature", ":community-feature:firebase-adapter")
}
