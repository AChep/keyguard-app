plugins {
    id("keyguard.android-application")
}

android {
    namespace = "com.artemchep.keyguard.autofillcontrol"

    defaultConfig {
        applicationId = "com.artemchep.keyguard.autofillcontrol"
        // Presentations and Field, the current dataset API, start at 33.
        minSdk = 33
        versionCode = 1
        versionName = "1"
    }
}

dependencies {
    implementation(libs.androidx.autofill)
}
