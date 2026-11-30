plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.elisalas.wristload"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.elisalas.wristload"
        minSdk = 30
        targetSdk = 35
        versionCode = 17
        versionName = "1.10.0"
        buildConfigField("String", "UPDATE_REPO", "\"${project.findProperty("updateRepo") ?: ""}\"")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { viewBinding = true; buildConfig = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            it.systemProperty("robolectric.dependency.repo.id", "gcs")
            it.systemProperty("robolectric.conscryptMode", "OFF")
        }
    }
    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/*.kotlin_module")
    }
}

dependencies {
    implementation(project(":libadb"))
    implementation("com.github.MuntashirAkon.spake2-java:spake2-android:2.2.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.81")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    // Face maker: sign the personal watch faces it builds, and pick theme colors from a photo
    implementation("com.android.tools.build:apksig:8.9.3")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}

// Ship the PC Stream watch app inside the phone app, so WristLoad can install it on the watch.
val copyWearApk by tasks.registering(Copy::class) {
    dependsOn(":wear:assembleRelease")
    from(project(":wear").layout.buildDirectory.file("outputs/apk/release/wear-release.apk"))
    into(layout.buildDirectory.dir("generated/wearApk"))
    rename { "wristload-watch.apk" }
}
// Ship the watch faces too: Photo Face, plus the My Face 1-3 templates the face maker fills in.
val copyFaceApk by tasks.registering(Copy::class) {
    dependsOn(":watchface:assembleRelease")
    val out = project(":watchface").layout.buildDirectory.dir("outputs/apk")
    from(out.map { it.dir("photo/release") }) { include("*.apk"); rename { "photo-face.apk" } }
    for (i in 1..3) from(out.map { it.dir("my$i/release") }) { include("*.apk"); rename { "my-face-$i.apk" } }
    into(layout.buildDirectory.dir("generated/wearApk"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/wearApk"))
tasks.named("preBuild") { dependsOn(copyWearApk, copyFaceApk) }
