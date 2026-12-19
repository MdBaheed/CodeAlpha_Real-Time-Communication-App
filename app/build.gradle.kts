plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "com.codealpha.syncroom"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "com.codealpha.syncroom"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
}

dependencies {
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    implementation("io.socket:socket.io-client:2.1.1")
}
