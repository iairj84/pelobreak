plugins {
    id("com.android.application")
}

android {
    namespace = "app.pelobreak.home"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "app.pelobreak.home"
        // The bike runs this, not the phone: Android 9 to 11. It is never on Play, so the
        // target matches the phone app rather than whatever the store requires.
        minSdk = 26
        targetSdk = 36
        // 7 / 1.6: Home updates itself from GitHub like it updates PeloBreak Ride, and the
        // card reads the version from the file name PeloBreak-Home-<version>.apk.
        versionCode = 7
        versionName = "1.6"
    }

    signingConfigs {
        // The bike will only install a signed build, and this one has to be signed before
        // PeloBreak carries it, so the same sideload key signs it here.
        create("sideload") {
            storeFile = rootProject.file("keystore/pelobreak-sideload.jks")
            storePassword = System.getenv("PELOBREAK_KEYSTORE_PASS")
            keyAlias = "pelobreak"
            keyPassword = System.getenv("PELOBREAK_KEYSTORE_PASS")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("sideload")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // The same catalogue the phone installs from: what an app is called, where its
    // releases live, and which certificate proves the build came from its author.
    implementation(project(":catalog"))
}
