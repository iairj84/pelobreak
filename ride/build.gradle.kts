plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    // His sources are here unmodified, so they keep their own package and its BuildConfig/R.
    namespace = "com.jackwallner.pelojack"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        // A fork, not his app: PeloBreak's ride APK on the bike, alongside the home screen.
        applicationId = "app.pelobreak.ride"
        // The bike runs this, not the phone: the same Android 8-11 the launcher covers.
        minSdk = 26
        targetSdk = 36
        // PeloBreak Home decides whether to offer an update by comparing version names, so a
        // release build is stamped with the same version the PeloBreak release carries.
        versionCode = (System.getenv("RIDE_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("RIDE_VERSION") ?: "0.1"
    }

    signingConfigs {
        // Signed before PeloBreak carries it, exactly like the home screen: the bike will
        // only install a signed build, and it has to be signed with the key the phone uses.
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

    buildFeatures {
        buildConfig = true
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Scenic classes play a YouTube video behind the numbers.
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    debugImplementation("androidx.compose.ui:ui-tooling")

    // Pelojack's tests: the workout files are parsed with org.json, which only the
    // device provides on Android, so the JVM tests need their own copy.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
