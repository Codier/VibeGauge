plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.codier.aiusagegauge"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.codier.aiusagegauge"
        minSdk = 26
        targetSdk = 35
        // Keep in lockstep with the published build number (bump on every APK):
        // versionName "1.0" ↔ versionCode 100.
        versionCode = 100
        versionName = "1.0"
    }

    // Optional release signing: set env vars (or gradle -P props) to sign release builds.
    //   VIBEGAUGE_KEYSTORE=/path/to/release.keystore
    //   VIBEGAUGE_KEYSTORE_PASS=...   VIBEGAUGE_KEY_ALIAS=... (default "vibegauge")
    val ksPath = System.getenv("VIBEGAUGE_KEYSTORE") ?: (project.findProperty("vibegaugeKeystore") as String?)
    val ksPass = System.getenv("VIBEGAUGE_KEYSTORE_PASS") ?: (project.findProperty("vibegaugeKeystorePass") as String?)
    val ksAlias = System.getenv("VIBEGAUGE_KEY_ALIAS") ?: (project.findProperty("vibegaugeKeyAlias") as String?) ?: "vibegauge"
    if (ksPath != null && ksPass != null) {
        signingConfigs {
            create("release") {
                storeFile = file(ksPath)
                storePassword = ksPass
                keyAlias = ksAlias
                keyPassword = ksPass
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            if (ksPath != null && ksPass != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        getByName("debug") {
            isMinifyEnabled = false
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")

    // Jetpack Glance (app widgets)
    implementation("androidx.glance:glance-appwidget:1.1.0")

    // Background refresh
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // Encrypted storage for the bridge URL + bearer token
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    // Networking
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Headless widget rendering for self-QA (Robolectric native graphics -> PNG)
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("junit:junit:4.13.2")
}
