plugins {
    id("com.android.application")
}

android {
    namespace = "com.lynkco.npatch.cred"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.lynkco.npatch.cred"
        minSdk = 28
        targetSdk = 34
        versionCode = 2
        versionName = "1.1.0"
    }

    signingConfigs {
        val keystoreFilePath = System.getenv("SIGNING_KEYSTORE_FILE")
        if (!keystoreFilePath.isNullOrBlank()) {
            create("release") {
                storeFile = file(keystoreFilePath)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD") ?: ""
                keyAlias = System.getenv("SIGNING_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD") ?: ""
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
}

dependencies {
    compileOnly(files("libs/xposed-api-stub.jar"))
}
