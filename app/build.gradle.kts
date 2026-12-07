plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
// Temporary comparison switch for the dependency audit; normal builds omit unused declarations.
val auditLegacyDependencies = providers.gradleProperty("pointifyAuditLegacyDependencies").orNull == "true"
val optimizedTest = providers.gradleProperty("pointifyOptimizedTest").orNull == "true"
val prPreview = providers.gradleProperty("pointifyPreview").orNull == "true"
val pointifyVersion = providers.gradleProperty("pointifyVersion").orElse("0.2.0").get()
val pointifyVersionCode = providers.gradleProperty("pointifyVersionCode").orElse("2").get().toInt()
android {
    namespace = "com.alroy.pointify"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.alroy.pointify"
        manifestPlaceholders["pointifyLabel"] = if (prPreview) "Pointify Preview" else "@string/app_name"
        minSdk = 35
        targetSdk = 35
        versionCode = pointifyVersionCode
        versionName = pointifyVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    val signingPath = System.getenv("POINTIFY_KEYSTORE_PATH")
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            testProguardFiles("proguard-android-test.pro")
            // CI-only signature for candidates and local instrumentation; never distributed as-is.
            if (prPreview || optimizedTest) signingConfig = signingConfigs.getByName("debug")
        }
        if (prPreview) {
            getByName("debug") {
                applicationIdSuffix = ".preview"
                versionNameSuffix = "-preview"
            }
            getByName("release") {
                applicationIdSuffix = ".preview"
                versionNameSuffix = "-preview"
            }
        }
    }
    if (optimizedTest) testBuildType = "release"
    if (signingPath != null) {
        signingConfigs.create("development") {
            storeFile = file(signingPath)
            storePassword = requireNotNull(System.getenv("POINTIFY_STORE_PASSWORD"))
            keyAlias = requireNotNull(System.getenv("POINTIFY_KEY_ALIAS"))
            keyPassword = requireNotNull(System.getenv("POINTIFY_KEY_PASSWORD"))
        }
        buildTypes.getByName("release").signingConfig = signingConfigs.getByName("development")
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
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
    if (auditLegacyDependencies) {
        implementation("androidx.compose.ui:ui-tooling-preview")
    }
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    // AndroidX Test references these annotations when its test APK is minified.
    androidTestImplementation("com.google.errorprone:error_prone_annotations:2.36.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.05.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
