plugins {
    id("com.android.library")
}
val ownerMintDiagnostic = providers.gradleProperty("pointifyOwnerMintDiagnostic").orNull == "true"
require(!ownerMintDiagnostic || rootProject.name == "Pointify") {
    "Owner reconciliation cannot be built as a standalone adapter."
}
android {
    namespace = "com.alroy.pointify.community.firebase"
    if (ownerMintDiagnostic) {
        sourceSets.getByName("debug").kotlin.directories += "src/ownerMintDiagnostic/kotlin"
    }
    compileSdk {
        version = release(37) { minorApiLevel = 0 }
    }
    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation(project(if (rootProject.name == "PointifyCommunityFeature") ":" else ":community-feature"))
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.1")
    // Auth 25.0.0 ships Kotlin 2.4 metadata; keep the pre-35 BoM until Kotlin is upgraded.
    implementation(platform("com.google.firebase:firebase-bom:34.17.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    api("androidx.work:work-runtime:2.10.1")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

// Inventory compressed resolved dependencies, not an APK-size prediction.
// Main app R8/resource shrinking and overlap must be measured after integration.
tasks.register("communityDependencyInventory") {
    doLast {
        val runtime = configurations.getByName("releaseRuntimeClasspath")
        // Filter project components before artifact selection: AGP exposes multiple
        // internal variants for local projects. Count only external resolved archives.
        val artifacts = runtime.incoming.artifactView {
            componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
        }.artifacts.artifacts.sortedBy { it.id.componentIdentifier.displayName }
        var total = 0L
        artifacts.forEach { artifact ->
            val size = artifact.file.length()
            total += size
            println("COMMUNITY_DEP ${artifact.id.componentIdentifier.displayName} ${artifact.file.name} ${size}")
        }
        println("COMMUNITY_DEP_ARCHIVE_BYTES $total")
    }
}
