plugins {
    id("com.android.application")
}

// "Photo Face": a Watch Face Format (no code) watch face with a photo slot the user fills from
// their phone, plus per-photo color themes. Installed on the watch by WristLoad.
android {
    namespace = "com.elisalas.wristload.face.photo"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.elisalas.wristload.face.photo"
        minSdk = 33
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        create("release") {
            storeFile = file("../wristload.jks")
            storePassword = "wristload"
            keyAlias = "wristload"
            keyPassword = "wristload"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
}
