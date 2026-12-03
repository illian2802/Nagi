plugins {
    id("com.android.application")
}

android {
    namespace = "app.nagi.browser"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.nagi.browser"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "0.6.0"
    }
}
