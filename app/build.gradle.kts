plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.haperwu.bsbforpiliplus"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "io.github.haperwu.bsbforpiliplus"
        minSdk = 24
        targetSdk = 37
        versionCode = 11
        versionName = "2.6.1"
        vectorDrawables.useSupportLibrary = true
    }

    signingConfigs {
        create("bsb") {
            // Local builds use build/bsb-release.jks; CI passes BSB_KEYSTORE (see .github/workflows/release.yml).
            val storePath = System.getenv("BSB_KEYSTORE") ?: "../build/bsb-release.jks"
            val store = file(storePath)
            if (store.exists()) {
                storeFile = store
                storePassword = System.getenv("BSB_STORE_PASSWORD") ?: "bsbforpiliplus"
                keyAlias = System.getenv("BSB_KEY_ALIAS") ?: "bsb"
                keyPassword = System.getenv("BSB_KEY_PASSWORD") ?: "bsbforpiliplus"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("bsb")
        }
        debug {
            signingConfig = signingConfigs.getByName("bsb")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.kotlin_module")
    }
}

dependencies {
    compileOnly(files("libs/xposed-api-82.jar"))

    implementation("androidx.navigationevent:navigationevent-compose:1.2.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")

    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.5-rc01")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.5-rc01")
    implementation("top.yukonga.miuix.kmp:miuix-icons-android:0.9.5-rc01")
}
