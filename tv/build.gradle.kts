import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val signing = Properties().apply { rootProject.file("signing/signing.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "com.tvlink.tv"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.tvlink.tv"
        minSdk = 24
        targetSdk = 28 // the TV is Android 9 and the app is sideloaded
        versionCode = 30
        versionName = "1.10.0"
        // The newest soft update published when this app is built: its files are in this app too, so older downloads are not used.
        val published = rootProject.file("content/manifest.json").takeIf { it.exists() }?.readText()?.let { Regex("\"version\": (\\d+)").find(it)?.groupValues?.get(1) } ?: "0"
        buildConfigField("int", "CONTENT", published)
    }
    signingConfigs {
        create("own") {
            storeFile = rootProject.file("signing/tvlink.jks"); storePassword = signing.getProperty("password")
            keyAlias = "tvlink"; keyPassword = signing.getProperty("password")
        }
    }
    buildTypes {
        release { signingConfig = signingConfigs.getByName("own"); isMinifyEnabled = false }
        debug { signingConfig = signingConfigs.getByName("own") }
    }
    // One APK per CPU type: the TV has very little free storage.
    splits { abi { isEnable = true; reset(); include("armeabi-v7a", "arm64-v8a"); isUniversalApk = false } }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions { unitTests.isReturnDefaultValues = true }
    lint { disable += "ExpiredTargetSdkVersion" }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation("org.videolan.android:libvlc-all:3.7.8")
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
