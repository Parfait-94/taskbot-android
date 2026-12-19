plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.taskbot.pr"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.taskbot.pr"
        minSdk = 30
        targetSdk = 34
        versionCode = 2
        versionName = "1.0-edge2.8.20"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
