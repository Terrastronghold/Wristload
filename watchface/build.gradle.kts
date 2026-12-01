plugins {
    id("com.android.application")
}

// "Photo Face": a Watch Face Format (no code) watch face with a photo slot the user fills from
// their phone, plus per-photo color themes. Installed on the watch by WristLoad.
android {
    namespace = "com.elisalas.wristload.face.photo"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.elisalas.wristload.face"
        minSdk = 33
        targetSdk = 35
        versionCode = 2
        versionName = "1.1"
    }

    signingConfigs {
        create("release") {
            storeFile = file("../wristload.jks")
            storePassword = "wristload"
            keyAlias = "wristload"
            keyPassword = "wristload"
        }
    }

    // "photo" = Photo Face (photo slot). "my1".."my3" = templates WristLoad fills with a picture
    // the user picks on the phone (image + "From your photo" colors), then re-signs and installs.
    flavorDimensions += "face"
    productFlavors {
        create("photo") {
            dimension = "face"
            applicationIdSuffix = ".photo"
            resValue("string", "app_name", "Photo Face")
        }
        for (i in 1..3) create("my$i") {
            dimension = "face"
            applicationIdSuffix = ".my$i"
            resValue("string", "app_name", "My Face $i")
        }
    }
    sourceSets {
        for (i in 1..3) getByName("my$i").res.srcDir("src/my/res")
    }

    buildTypes {
        release {
            // Watch Face Format faces must contain no code: R8 strips the generated R/BuildConfig classes
            // so there's no classes.dex. Keep resources (the XML references them by name).
            isMinifyEnabled = true
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
}
