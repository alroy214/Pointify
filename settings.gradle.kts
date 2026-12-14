pluginManagement {
    resolutionStrategy {
        eachPlugin {
            val version = requested.version
            if (requested.id.id == "org.jetbrains.kotlin.plugin.compose" && version != null) {
                // Use the same JetBrains implementation directly instead of a separate marker lookup.
                useModule("org.jetbrains.kotlin:compose-compiler-gradle-plugin:$version")
            }
        }
    }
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
