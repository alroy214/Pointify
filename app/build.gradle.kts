plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val prPreview = providers.gradleProperty("pointifyPreview").orNull == "true"
android {
    namespace = "com.alroy.pointify"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.alroy.pointify"
        manifestPlaceholders["pointifyLabel"] = if (prPreview) "Pointify Preview" else "@string/app_name"
        minSdk = 35
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0-dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    if (prPreview) {
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
        }
    }
    val signingPath = System.getenv("POINTIFY_KEYSTORE_PATH")
    if (signingPath != null) {
        signingConfigs.create("development") {
            storeFile = file(signingPath)
            storePassword = requireNotNull(System.getenv("POINTIFY_STORE_PASSWORD"))
            keyAlias = requireNotNull(System.getenv("POINTIFY_KEY_ALIAS"))
            keyPassword = requireNotNull(System.getenv("POINTIFY_KEY_PASSWORD"))
        }
        buildTypes.getByName("debug").signingConfig = signingConfigs.getByName("development")
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.datastore:datastore-preferences:1.1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
