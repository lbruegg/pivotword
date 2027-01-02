import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The signing key is deliberately kept outside the project. Without it, the release APK is unsigned.
val signingDir = File(System.getProperty("user.home"), ".android/reader-app")
val signing = File(signingDir, "signing.properties").takeIf { it.exists() }
    ?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "io.github.lbruegg.pivotword"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.github.lbruegg.pivotword"
        minSdk = 23
        targetSdk = 35
        versionCode = 6
        versionName = "1.5"
    }
    signingConfigs {
        if (signing != null) create("release") {
            storeFile = File(signingDir, "release.jks")
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("storePassword")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release { signingConfig = signingConfigs.findByName("release") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies { testImplementation("junit:junit:4.13.2") }
