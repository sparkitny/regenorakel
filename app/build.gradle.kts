import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "de.regenorakel"
    compileSdk = 35

    defaultConfig {
        applicationId = "de.regenorakel"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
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
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // Required by F-Droid: exclude encrypted Google Play dependency metadata block
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // MapLibre Native Android SDK
    implementation("org.maplibre.gl:android-sdk:13.7.1")

    // Jetpack Compose BOM + Material 3
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Activity, Lifecycle & ViewModel
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // WorkManager for background rain alerts & widget updates
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // Debug tooling
    debugImplementation("androidx.compose.ui:ui-tooling")
}

// Automatically copy built APKs / Play Store AABs to optional local sync folder configured in local.properties
val localPropertiesFile = rootProject.file("local.properties")
val localProperties = Properties().apply {
    if (localPropertiesFile.exists()) {
        localPropertiesFile.inputStream().use { load(it) }
    }
}
val syncAppsDirPath = localProperties.getProperty("syncAppsDir")
val syncAppsDir = syncAppsDirPath?.let { file(it) }

tasks.register<Copy>("copyDebugApkToSync") {
    from(layout.buildDirectory.file("outputs/apk/debug/app-debug.apk"))
    if (syncAppsDir != null) into(syncAppsDir)
    rename { "regenorakel-debug.apk" }
    onlyIf { syncAppsDir?.parentFile?.exists() == true }
}

tasks.register<Copy>("copyReleaseApkToSync") {
    from(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
    if (syncAppsDir != null) into(syncAppsDir)
    rename { "regenorakel-release.apk" }
    onlyIf { syncAppsDir?.parentFile?.exists() == true }
}

tasks.register<Copy>("copyReleaseAabToSync") {
    from(layout.buildDirectory.file("outputs/bundle/release/app-release.aab"))
    if (syncAppsDir != null) into(syncAppsDir)
    rename { "regenorakel-release.aab" }
    onlyIf { syncAppsDir?.parentFile?.exists() == true }
}

tasks.configureEach {
    when (name) {
        "assembleDebug" -> finalizedBy("copyDebugApkToSync")
        "assembleRelease" -> finalizedBy("copyReleaseApkToSync")
        "bundleRelease" -> finalizedBy("copyReleaseAabToSync")
    }
}
