plugins { id("com.android.application") version "9.1.1" }
android {
    namespace = "com.alroy.pointify.vectorlab"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.alroy.pointify.vectorlab"
        minSdk = 36
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    packaging { resources { merges += "META-INF/xposed/*" } }
}
dependencies { compileOnly("io.github.libxposed:api:102.0.0") }
