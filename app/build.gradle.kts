import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties()
if (keystorePropsFile.exists()) {
    FileInputStream(keystorePropsFile).use { keystoreProps.load(it) }
}

android {
    namespace = "com.hyperdualcam.xiaomi15tpro"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.hyperdualcam.xiaomi15tpro"
        minSdk = 29
        targetSdk = 35
        versionCode = 320
        versionName = "3.2.0"
        buildConfigField("String", "ORIGIN_CREATORS", "\"Pecorine & zhankyou\"")
        buildConfigField("String", "ORIGIN_URL", "\"https://github.com/zhankyou\"")
        buildConfigField("String", "ORIGIN_FREE_NOTICE", "\"Original Creators: Pecorine & zhankyou | https://github.com/zhankyou | Free Open-Source APK (100% Gratis / Not For Sale)\"")
        buildConfigField("String", "ORIGIN_SEAL_SHA256", "\"46172e036da3a10622891c76bbde2de5f5c87efc9ac55b5d7f1efb2b06681a25\"")
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            signingConfig = if (keystorePropsFile.exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = false
        buildConfig = true
    }
}

dependencies {
    // Pure Android SDK (API 29-35) + Kotlin stdlib only:
    // Zero AndroidX Startup / ProfileInstaller ContentProviders that can crash under R8!
    testImplementation("junit:junit:4.13.2")
}
