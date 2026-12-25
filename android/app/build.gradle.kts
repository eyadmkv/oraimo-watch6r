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
        versionCode = 3
        versionName = "2.1.0"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
        unitTests.all { it.maxHeapSize = "768m" }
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
