import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
val prPreview = providers.gradleProperty("pointifyPreview").orNull == "true"
val pointifyVersion = providers.gradleProperty("pointifyVersion").orElse("0.2.0").get()
val pointifyVersionCode = providers.gradleProperty("pointifyVersionCode").orElse("2").get().toInt()
val previewVersionSuffix = if (pointifyVersionCode > 100_000) {
    "-preview-${pointifyVersionCode - 100_000}"
} else {
    "-preview"
}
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
        manifestPlaceholders["pointifyLabel"] =
            if (prPreview) "Pointify Preview" else "@string/app_name"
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
        versionName = pointifyVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    val signingPath = System.getenv("POINTIFY_KEYSTORE_PATH")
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
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.datastore:datastore-preferences:1.1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // Keep the existing Lifecycle version: Compose requires it transitively.
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.05.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // Compose pulls an older Espresso transitively. 3.7.0 fixes InputManager reflection on API 37.
    // https://github.com/android/android-test/issues/2507
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
}
