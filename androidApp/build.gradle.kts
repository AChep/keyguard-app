import com.artemchep.keyguard.buildplugins.android.configureKeyguardApplication

plugins {
    id("keyguard.application-root")
    id("keyguard.crypto-dependency-check")
    id("keyguard.android-application")
    alias(libs.plugins.compose)
    alias(libs.plugins.kotlin.plugin.compose)
    alias(libs.plugins.kotlin.plugin.parcelize)
    alias(libs.plugins.kotlin.plugin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.google.services)
    alias(libs.plugins.crashlytics)
    alias(libs.plugins.baseline.profile)
}

/** A Gradle property as a Java string literal; empty when it is not set. */
fun googleDriveProperty(name: String): String {
    val value = providers.gradleProperty(name).orNull?.trim().orEmpty()
    require(value.all { it.isLetterOrDigit() || it in ".-_" }) {
        "The Gradle property '$name' is not an OAuth client ID."
    }
    return "\"$value\""
}

android {
    configureKeyguardApplication(project)

    // The network proxy contract of the desktop tests, on the Android socket stack.
    sourceSets.getByName("androidTest").kotlin.directories.add("../common/src/networkProxyJvmTest/kotlin")

    if (providers.gradleProperty("keyguard.mtlsTests").map(String::toBoolean).getOrElse(false)) {
        sourceSets.getByName("androidTest").kotlin.directories.addAll(
            listOf("src/mtlsTest/kotlin", "../common/src/mtlsTest/kotlin", "../common/src/mtlsJvmTest/kotlin"),
        )
    }

    // The Google OAuth clients that the none flavor signs in to Google Drive
    // with; the playStore flavor uses Google Play services instead. Without
    // them, Google Drive is not available. Set them in
    // ~/.gradle/gradle.properties, or as ORG_GRADLE_PROJECT_ variables in CI.
    defaultConfig {
        buildConfigField("String", "GOOGLE_DRIVE_CLIENT_ID", googleDriveProperty("googleDriveAndroidClientId"))
    }

    buildTypes {
        getByName("debug") {
            buildConfigField("String", "GOOGLE_DRIVE_CLIENT_ID", googleDriveProperty("googleDriveAndroidDebugClientId"))
        }
        create("benchmarkRelease") {
            signingConfig = signingConfigs.getByName("debug")
        }
        create("nonMinifiedRelease") {
            signingConfig = signingConfigs.getByName("debug")
        }
    }
}

androidComponents {
    listOf(
        "benchmarkRelease",
        "nonMinifiedRelease",
    ).forEach { buildType ->
        onVariants(selector().withBuildType(buildType)) { variant ->
            variant.sources.kotlin?.addStaticSourceDirectory(
                "src/benchmarkShared/kotlin",
            )
            variant.sources.manifests.addStaticManifestFile(
                "src/benchmarkShared/AndroidManifest.xml",
            )
        }
    }
    onVariants(selector().withBuildType("benchmarkRelease")) { variant ->
        variant.sources.manifests.addStaticManifestFile(
            "src/benchmarkRelease/AndroidManifest.xml",
        )
    }
}

dependencies {
    implementation(libs.koin.core)
    implementation(libs.koin.android)
    implementation(libs.koin.compose)
    implementation(project(":common"))
    implementation(project(":feature:android-ipc-android"))
    implementation(project(":feature:autofill-keyboard-android"))
    implementation(project(":feature:qr-scanner-android"))
    implementation(project(":feature:passkey-hybrid-android"))
    // Device-to-device sync over WebRTC. Never on Wear.
    implementation(project(":util:webrtc"))
    implementation(project(":feature:p2p-webrtc"))
    baselineProfile(project(":androidBenchmark"))

    // Credential exchange (CXF/CXP) export registration relies on the
    // Play Services backend and only wired into the playStore flavor.
    "playStoreImplementation"(libs.androidx.credentials.providerevents.play.services)
    // Google Drive sign-in. The none flavor signs in in the browser instead.
    "playStoreImplementation"(libs.google.play.services.auth)

    // Unit tests
    testImplementation(kotlin("test"))
    testImplementation(libs.junit)

    // Android tests
    androidTestImplementation(kotlin("test-junit"))
    androidTestImplementation(project(":androidTest"))
    androidTestImplementation(project(":util:crypto"))
    androidTestImplementation(project(":util:io"))
    androidTestImplementation(libs.androidx.arch.core.testing)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.core.ktx)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.test.espresso.web)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.ext.junit.ktx)
    androidTestImplementation(libs.google.zxing.core)
}

kotlin {
    compilerOptions {
        optIn.add("androidx.compose.material.ExperimentalMaterialApi")
        val args = listOf(
            "-Xexpect-actual-classes",
        )
        freeCompilerArgs.addAll(args)
    }
}
