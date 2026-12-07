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
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.firebase:firebase-appcheck-playintegrity")
    testImplementation("junit:junit:4.13.2")
}
