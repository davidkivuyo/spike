plugins {
    id("com.android.application")
}

android {
    namespace = "app.protect.spike"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.protect.spike"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1-spike"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
