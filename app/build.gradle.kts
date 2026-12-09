plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.pelobreak"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "app.pelobreak"
        minSdk = 26
        targetSdk = 36
        // scripts/release.sh sets these for the release it is building. The fallback is
        // the last phone release, so a hand build still says something true.
        versionCode = (System.getenv("APP_VERSION_CODE") ?: "827").toInt()
        versionName = System.getenv("APP_VERSION") ?: "0.8.27"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // BuildConfig.VERSION_NAME/CODE are what the updater compares against.
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            excludes += "/META-INF/LICENSE.md"
            excludes += "/META-INF/LICENSE-notice.md"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/DEPENDENCIES"
        }
    }
}

// The bike's home screen is its own tiny app. It is built and signed first, carried
// inside this APK, and installed over adb like everything else PeloBreak sends.
val stageHomeApk = tasks.register<Copy>("stageHomeApk") {
    dependsOn(":home:assembleRelease")
    from(rootProject.layout.projectDirectory.file("home/build/outputs/apk/release/home-release.apk"))
    into(layout.projectDirectory.dir("src/main/assets"))
    rename { "pelobreak-home.apk" }
}

// Every variant's asset merge runs after preBuild, so the APK is in place before it.
tasks.named("preBuild") { dependsOn(stageHomeApk) }

// PeloBreak Ride travels the same way: built, signed, carried here, installed on the bike.
// Only release builds need it, so a debug build does not have to sign the bike app.
tasks.register<Copy>("stageRideApk") {
    dependsOn(":ride:assembleRelease")
    from(rootProject.layout.projectDirectory.file("ride/build/outputs/apk/release/ride-release.apk"))
    into(layout.projectDirectory.dir("src/main/assets"))
    rename { "pelobreak-ride.apk" }
}

// Same place in the graph as the home screen, so every task that reads the assets folder
// (asset merge, lint) sees the file and depends on the task that writes it.
tasks.named("preBuild") { dependsOn("stageRideApk") }

dependencies {
    implementation(project(":catalog"))
    val composeBom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation("com.flyfishxu:kadb:2.1.5")
    implementation("com.flyfishxu:kadb-mdns:2.1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
