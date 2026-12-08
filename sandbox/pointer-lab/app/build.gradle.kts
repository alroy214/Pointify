plugins { id("com.android.application") version "9.1.1" }
android {
    namespace = "com.alroy.pointify.sandbox"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.alroy.pointify.sandbox"
        minSdk = 29
        targetSdk = 35
        versionCode = 3
        versionName = "0.3.0"
    }
    androidResources { noCompress += "png" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
