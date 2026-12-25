import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
}

android {
    namespace = "com.eyadmkv.watch6r"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.eyadmkv.watch6r"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "2.3.1"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
        unitTests.all { it.maxHeapSize = "768m" }
    }

    // Release signing. The keystore and its passwords live outside the repo, in a
    // properties file whose path comes from WATCH_KEYSTORE_PROPERTIES; without it
    // the release build is simply unsigned, never debug-signed.
    val signingProps = System.getenv("WATCH_KEYSTORE_PROPERTIES")?.let { File(it) }
        ?.takeIf { it.exists() }
        ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }

    signingConfigs {
        if (signingProps != null) {
            create("release") {
                storeFile = File(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // OnBackPressedDispatcher: onBackPressed is deprecated and stops working on a future target.
    implementation("androidx.activity:activity:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
