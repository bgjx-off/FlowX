plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.motion.flowx"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.motion.flowx"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }

    // compat32 = 32-bit phones, Android 8 and up (minSdk 26 covers Android 8 through current)
    flavorDimensions += "target"
    productFlavors {
        create("compat32") {
            dimension = "target"
            minSdk = 26
            versionCode = 11
            versionNameSuffix = "-compat32"
            ndk { abiFilters += listOf("armeabi-v7a") }
        }
    }

    // Optional real signing key (CI secrets). Without it, release APKs are signed with the debug key.
    val ksPath: String? = System.getenv("FLOWX_KEYSTORE")
    if (ksPath != null && file(ksPath).exists()) {
        signingConfigs {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("FLOWX_STORE_PASS")
                keyAlias = System.getenv("FLOWX_KEY_ALIAS")
                keyPassword = System.getenv("FLOWX_KEY_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        resources.excludes += setOf("META-INF/**", "**/*.kotlin_module")
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    // JavaScript engine used for shape definitions and script-driven effects (interpreted mode, works on Android)
    implementation("org.mozilla:rhino:1.7.14")
}
