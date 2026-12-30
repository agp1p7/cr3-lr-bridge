plugins {
    id("com.android.application")
}

android {
    namespace = "com.cr3bridge.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cr3bridge.app"
        minSdk = 28
        targetSdk = 35
        versionCode = 13
        versionName = "5.1"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("../AndroidManifest.xml")
            java.setSrcDirs(listOf("../src"))
            res.setSrcDirs(listOf("../res"))
        }
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("cr3bridge-debug.jks")
            storePassword = "android123"
            keyAlias = "cr3bridge"
            keyPassword = "android123"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation("com.google.mlkit:face-detection:16.1.7")
}
