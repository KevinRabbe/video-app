plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Keep the signing key private. CI debug artifacts use ephemeral debug certificates;
// a reusable personal release key must never be checked into this repository.
val personalKeystore = System.getenv("VIDEO_APP_KEYSTORE_FILE")
val personalStorePassword = System.getenv("VIDEO_APP_KEYSTORE_PASSWORD")
val personalAlias = System.getenv("VIDEO_APP_KEY_ALIAS")
val personalKeyPassword = System.getenv("VIDEO_APP_KEY_PASSWORD")
val signingValues = listOf(personalKeystore, personalStorePassword, personalAlias, personalKeyPassword)
val personalSigningReady = signingValues.all { !it.isNullOrBlank() }
if (!personalSigningReady && signingValues.any { !it.isNullOrBlank() }) {
    error("Personal APK signing is incomplete: configure all VIDEO_APP_KEYSTORE_* and VIDEO_APP_KEY_* variables.")
}

val personalVersionCode = System.getenv("VIDEO_APP_VERSION_CODE")?.let { supplied ->
    supplied.toIntOrNull()?.takeIf { it > 0 }
        ?: error("VIDEO_APP_VERSION_CODE must be a positive integer.")
} ?: 1

android {
    namespace = "dev.kevinrabbe.videoapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.kevinrabbe.videoapp"
        minSdk = 26
        targetSdk = 35
        versionCode = personalVersionCode
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    signingConfigs {
        if (personalSigningReady) {
            create("personalRelease") {
                storeFile = file(personalKeystore!!)
                storePassword = personalStorePassword
                keyAlias = personalAlias
                keyPassword = personalKeyPassword
            }
        }
    }

    buildTypes {
        if (personalSigningReady) {
            create("personalTest") {
                initWith(getByName("debug"))
                signingConfig = signingConfigs.getByName("personalRelease")
                matchingFallbacks += listOf("debug")
            }
        }

        release {
            isMinifyEnabled = false
            if (personalSigningReady) {
                signingConfig = signingConfigs.getByName("personalRelease")
            }
        }
    }
}

// Keep real external-host tests out of routine PR emulator runs. A dedicated
// opt-in workflow includes this source set and runs its single acceptance test.
if (providers.gradleProperty("includeLiveSourceSmoke").orNull == "true") {
    android.sourceSets.getByName("androidTest").java.srcDir("src/liveAndroidTest/java")
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

