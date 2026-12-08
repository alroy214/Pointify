plugins { id("com.android.application") version "9.1.1" }
android {
    namespace = "com.alroy.pointify.s10lab"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.alroy.pointify.s10lab"
        minSdk = 31
        targetSdk = 31
        versionCode = 2
        versionName = "0.2.0-s10"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    packaging { resources { merges += "META-INF/xposed/*" } }
}
dependencies { compileOnly("io.github.libxposed:api:102.0.0") }
