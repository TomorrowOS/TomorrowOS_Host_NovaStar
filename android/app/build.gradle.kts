plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tomorrowos.host.novastar"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.tomorrowos.host.novastar"
        // Android 11 (API 30) is the target. The code is written so older versions
        // down to Android 5 can be supported by adding to the compat package.
        minSdk = 21
        // targetSdk 30 keeps the behaviour of Android 11 on the TB30 and avoids the
        // storage and background rules of later versions.
        targetSdk = 30
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    // Web files are copied here by cli/build.js. Keep them uncompressed so the
    // local server can stream them.
    androidResources {
        noCompress("html", "js", "css", "json")
    }

    lint {
        // The device runs Android 11, so the "target SDK is too old" check is expected.
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.media3:media3-exoplayer:1.2.1")
    implementation("androidx.media3:media3-datasource:1.2.1")
    implementation("androidx.media3:media3-common:1.2.1")
}
