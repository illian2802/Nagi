plugins {
    id("com.android.application")
}

val nagiVersion = providers.gradleProperty("nagiVersion").getOrElse("0.7.1")
val nagiVersionParts = nagiVersion.split(".").map { it.toInt() }
require(nagiVersionParts.size == 3) { "nagiVersion must use MAJOR.MINOR.PATCH" }
val nagiVersionCode = nagiVersionParts[0] * 1_000_000 + nagiVersionParts[1] * 1_000 + nagiVersionParts[2]

android {
    namespace = "app.nagi.browser"
    compileSdk = 36
    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "app.nagi.browser"
        minSdk = 26
        targetSdk = 35
        versionCode = nagiVersionCode
        versionName = nagiVersion
    }
}
