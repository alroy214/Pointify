import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
val galaxyStore = providers.gradleProperty("pointifyStore").orNull == "true"
val expertLabPath = providers.gradleProperty("pointifyPrivateExpertLabPath").orNull
val expertLab = expertLabPath?.let(::file)
val previewExpert = providers.gradleProperty("pointifyPreviewExpertPath").orNull?.let(::file)
val previewFirebase = providers.gradleProperty("pointifyPreviewFirebasePath").orNull?.let(::file)
val embeddedSprite = providers.gradleProperty("pointifyEmbeddedSpritePath").orNull?.let(::file)
val downloadedSprite = providers.gradleProperty(
    "pointifyDownloadableSpritePath"
).orNull?.let(::file)
require(embeddedSprite == null || downloadedSprite == null)
val spritePreview = embeddedSprite ?: downloadedSprite
val spriteLocalLab = providers.gradleProperty("pointifyEmbeddedSpriteLocalLab").orNull == "true"
val prPreview = providers.gradleProperty("pointifyPreview").orNull == "true"
val ownerMintDiagnostic = providers.gradleProperty("pointifyOwnerMintDiagnostic").orNull == "true"
require(
    !ownerMintDiagnostic || (
        prPreview && !galaxyStore && expertLab == null && previewExpert == null &&
            previewFirebase != null &&
            providers.gradleProperty("pointifyCommunityOnline").orNull != "true" &&
            System.getenv("POINTIFY_KEYSTORE_PATH") == null &&
            gradle.startParameter.taskNames.isNotEmpty() &&
            gradle.startParameter.taskNames.all {
                it in
                    setOf(":app:assembleDebug", ":app:assembleDebugAndroidTest")
            }
        )
) {
    "Owner reconciliation is only for explicit, isolated Preview debug APK and instrumentation APK assembly."
}
val pointifyVersion = providers.gradleProperty("pointifyVersion").orElse("0.2.0").get()
val pointifyVersionCode = providers.gradleProperty("pointifyVersionCode").orElse("2").get().toInt()
val previewVersionSuffix = if (pointifyVersionCode > 100_000) {
    "-preview-${pointifyVersionCode - 100_000}"
} else {
    "-preview"
}
val pointifyReleaseChannel =
    providers.gradleProperty("pointifyReleaseChannel").orElse("unknown").get()
require(pointifyReleaseChannel in setOf("stable", "preview", "custom", "unknown"))
require(
    expertLab == null || (
        !galaxyStore && System.getenv("POINTIFY_KEYSTORE_PATH") == null &&
            providers.gradleProperty("pointifyCommunityOnline").orNull != "true"
        )
) {
    "The private Expert lab cannot use Store, live Community or release signing."
}
require(
    previewExpert == null || (
        expertLab == null && prPreview && !galaxyStore &&
            System.getenv("POINTIFY_KEYSTORE_PATH") == null &&
            providers.gradleProperty("pointifyCommunityOnline").orNull != "true"
        )
) {
    "Expert Preview inputs are only permitted in the offline, unprivileged PR Preview build."
}
require(
    previewFirebase == null || (
        prPreview && !galaxyStore && expertLab == null &&
            System.getenv("POINTIFY_KEYSTORE_PATH") == null &&
            providers.gradleProperty("pointifyCommunityOnline").orNull != "true" &&
            previewFirebase.resolve("pointify-community-preview.json").isFile
        )
) { "Firebase Android client configuration is permitted only for the opt-in ordinary PR Preview." }
require(!spriteLocalLab || (spritePreview != null && !prPreview))
require(
    spritePreview == null || (
        previewExpert == null && expertLab == null &&
            (!spriteLocalLab || previewFirebase == null) &&
            (prPreview || spriteLocalLab) && !galaxyStore &&
            System.getenv("POINTIFY_KEYSTORE_PATH") == null &&
            providers.gradleProperty("pointifyCommunityOnline").orNull != "true"
        )
) {
    "Embedded pixel-art inputs are permitted only in an offline Preview or isolated debug lab."
}
require(!galaxyStore || !prPreview) { "Galaxy Store and PR Preview are separate builds." }
val supportedAppLanguages = listOf("en" to "en", "he" to "iw", "es" to "es")
val bundledAppLanguages = supportedAppLanguages.filter { (tag, qualifier) ->
    tag == "en" || file("src/main/res/values-$qualifier/strings.xml").isFile
}
val localeInventoryFile = rootProject.layout.projectDirectory.file("docs/localization-status.json")
val localeInventory =
    JsonSlurper().parseText(providers.fileContents(localeInventoryFile).asText.get()) as Map<*, *>
val applicationLocales = ((localeInventory["app"] as Map<*, *>)["locales"] as Map<*, *>)
val pendingAppLanguages = bundledAppLanguages.filter { (_, qualifier) ->
    (applicationLocales["values-$qualifier"] as? String)?.endsWith("-review-pending") == true
}
android {
    namespace = "com.alroy.pointify"
    compileSdk {
        version = release(37) { minorApiLevel = 0 }
    }
    defaultConfig {
        applicationId = "com.alroy.pointify"
        manifestPlaceholders["pointifyApplicationClass"] =
            if (prPreview) {
                "com.alroy.pointify.PointifyCommunityPreviewApplication"
            } else {
                "android.app.Application"
            }
        manifestPlaceholders["pointifyLabel"] =
            if (expertLab != null || spriteLocalLab) {
                "Pointify Expert Lab"
            } else if (prPreview) {
                "Pointify Preview"
            } else {
                "@string/app_name"
            }
        manifestPlaceholders["pointifyReleaseChannel"] =
            if (prPreview) "preview" else pointifyReleaseChannel
        // Use only the languages shipped by this app, not dependency resource locales.
        resourceConfigurations.addAll(bundledAppLanguages.map { it.second })
        resValue(
            "string",
            "pointify_bundled_language_tags",
            bundledAppLanguages.joinToString(",") { it.first }
        )
        if (pendingAppLanguages.isNotEmpty()) {
            resValue("bool", "pointify_app_translation_review_pending", "true")
        } else {
            resValue("bool", "pointify_app_translation_review_pending", "false")
        }
        minSdk = 29
        targetSdk = 37
        versionCode = pointifyVersionCode
        versionName = if (galaxyStore) "$pointifyVersion-gx" else pointifyVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    val signingPath = System.getenv("POINTIFY_KEYSTORE_PATH")
    require(!galaxyStore || signingPath == null) {
        "The Galaxy Store candidate must not use the GitHub signing key."
    }
    if (galaxyStore) {
        sourceSets.getByName("main").kotlin.directories += "src/galaxyStore/java"
    } else {
        sourceSets.getByName("main").kotlin.directories += "src/githubUpdater/java"
        sourceSets.getByName("main").res.directories += "src/githubUpdater/res"
        sourceSets.getByName("test").kotlin.directories += "src/test/githubUpdater/java"
        sourceSets.getByName("androidTest").kotlin.directories +=
            "src/androidTest/githubUpdater/java"
        val updaterManifest =
            if (prPreview) {
                "src/communityTablet/AndroidManifest.xml"
            } else {
                "src/githubUpdater/AndroidManifest.xml"
            }
        sourceSets.getByName("debug").manifest.srcFile(updaterManifest)
        sourceSets.getByName("release").manifest.srcFile(updaterManifest)
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // CI-only signature for candidates and local instrumentation; never distributed as-is.
            if (prPreview) signingConfig = signingConfigs.getByName("debug")
            if (previewExpert != null) proguardFiles("src/expertPreview/expert-r8.pro")
            if (downloadedSprite != null) proguardFiles("src/spritePack/sprite-r8.pro")
            if (embeddedSprite != null) proguardFiles("src/spriteExpert/sprite-r8.pro")
        }
        if (prPreview) {
            getByName("debug") {
                applicationIdSuffix = ".preview"
                versionNameSuffix = previewVersionSuffix
            }
            getByName("release") {
                applicationIdSuffix = ".preview"
                versionNameSuffix = previewVersionSuffix
            }
        }
    }
    if (signingPath != null) {
        signingConfigs.create("development") {
            storeFile = file(signingPath)
            storePassword = requireNotNull(System.getenv("POINTIFY_STORE_PASSWORD"))
            keyAlias = requireNotNull(System.getenv("POINTIFY_KEY_ALIAS"))
            keyPassword = requireNotNull(System.getenv("POINTIFY_KEY_PASSWORD"))
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("development")
    }
    sourceSets.getByName("main").kotlin.directories +=
        if (prPreview) "src/communityTablet/java" else "src/communityDisabled/java"
    if (ownerMintDiagnostic) {
        sourceSets.getByName("androidTest").kotlin.directories +=
            "src/ownerMintDiagnosticTest/kotlin"
    }
    if (prPreview) {
        sourceSets.getByName("androidTest").kotlin.directories += "src/communityTablet/androidTest"
        sourceSets.getByName("main").assets.srcDir("src/previewFreeText/assets")
    }
    if (prPreview && providers.gradleProperty("pointifyCommunityOnline").orNull == "true") {
        sourceSets.getByName("main").assets.srcDir("src/communityIntegration/assets")
    }
    if (previewFirebase != null) sourceSets.getByName("main").assets.srcDir(previewFirebase)
    if (spritePreview != null) {
        sourceSets.getByName("main").kotlin.directories += "src/spriteExpert/java"
        if (downloadedSprite != null) {
            sourceSets.getByName("main").kotlin.directories += "src/spritePack/java"
            sourceSets.getByName("test").kotlin.directories += "src/spritePack/test"
        } else {
            sourceSets.getByName("main").kotlin.directories += "src/spriteOrt/java"
            sourceSets.getByName("androidTest").kotlin.directories += "src/spriteExpert/androidTest"
        }
        sourceSets.getByName("main").jniLibs.directories += spritePreview.resolve("jniLibs").path
        sourceSets.getByName("main").assets.directories += spritePreview.resolve("assets").path
        packaging.jniLibs.useLegacyPackaging = true
        if (spriteLocalLab) {
            buildTypes.getByName("debug") {
                applicationIdSuffix = ".preview.expertlab"
                versionNameSuffix = "-spritelab"
            }
        }
    } else if (previewExpert != null) {
        val expertSource = rootProject.file("private-expert-lab")
        sourceSets.getByName("main").kotlin.directories += expertSource.resolve("java").path
        sourceSets.getByName("main").res.directories += expertSource.resolve("res").path
        sourceSets.getByName("main").jniLibs.directories += previewExpert.resolve("jniLibs").path
        sourceSets.getByName("main").assets.directories += previewExpert.resolve("assets").path
        // Page-aligned ARM64 libraries are extracted by Android from this compressed APK.
        // This does not alter the publisher's optimized-versus-debug size gate.
        packaging.jniLibs.useLegacyPackaging = true
    } else if (expertLab != null) {
        sourceSets.getByName("debug").kotlin.directories += expertLab.resolve("java").path
        sourceSets.getByName("debug").jniLibs.srcDir(expertLab.resolve("jniLibs"))
        sourceSets.getByName("debug").res.srcDir(expertLab.resolve("res"))
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".preview.expertlab"
            versionNameSuffix = "-expertlab"
        }
        defaultConfig.ndk.abiFilters.add("arm64-v8a")
    } else {
        sourceSets.getByName("main").kotlin.directories += "src/standardExpertMount/java"
    }
    androidResources { generateLocaleConfig = true }
    buildFeatures {
        compose = true
        resValues = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility =
            JavaVersion.VERSION_17
    }
}
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        if (prPreview) {
            // Keep the same R8 output compressed in Preview, with or without Expert assets.
            variant.packaging.dex.useLegacyPackaging.set(true)
        }
    }

    beforeVariants(selector().withBuildType("release")) { variant ->
        if (expertLab != null || spriteLocalLab) variant.enable = false
    }
}
dependencies {
    if (embeddedSprite != null) {
        implementation(files(embeddedSprite.resolve("onnxruntime-android.jar")))
    } else if (previewExpert != null) {
        implementation(files(previewExpert.resolve("onnxruntime-android.jar")))
    } else if (expertLab != null) {
        debugImplementation(files(expertLab.resolve("dependencies/onnxruntime-android.aar")))
    }
    if (prPreview) {
        implementation(project(":community-feature"))
        implementation(project(":community-feature:firebase-adapter"))
    }
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.datastore:datastore-preferences:1.1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.google.mlkit:genai-prompt:1.0.0-beta5")
    // Keep the existing Lifecycle version: Compose requires it transitively.
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.05.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // Compose pulls an older Espresso transitively. 3.7.0 fixes InputManager reflection on API 37.
    // https://github.com/android/android-test/issues/2507
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
}
