plugins {
    id("com.android.library")
}
android {
    namespace = "com.alroy.pointify.community.firebase"
    compileSdk {
        version = release(37) { minorApiLevel = 0 }
    }
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    // Auth 25.0.0 ships Kotlin 2.4 metadata; keep the pre-35 BoM until Kotlin is upgraded.
    implementation(platform("com.google.firebase:firebase-bom:34.17.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.firebase:firebase-appcheck-playintegrity")
    testImplementation("junit:junit:4.13.2")
}
