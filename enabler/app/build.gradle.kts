plugins { id("com.android.application") version "9.1.1" }
android {
    namespace = "com.alroy.pointify.enabler"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.alroy.pointify.enabler"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1-dev"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { resources { merges += "META-INF/xposed/*" } }
}
dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    testImplementation("junit:junit:4.13.2")
}
