plugins { id("com.android.application") version "9.1.1" }
android {
    namespace = "com.alroy.pointify.enabler"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.alroy.pointify.enabler"
        minSdk = 29
        targetSdk = 36
        versionCode = providers.gradleProperty("pointifyVersionCode").orElse("1").get().toInt()
        versionName = providers.gradleProperty("pointifyVersion").orElse("1.0.0").get()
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
