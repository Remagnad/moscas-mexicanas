plugins {
    id("com.android.application")
}

android {
    namespace = "com.remagnad.moscasmexicanas"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.remagnad.moscasmexicanas.iconsquircle"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
        }
    }
}
