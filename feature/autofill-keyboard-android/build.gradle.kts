plugins {
    id("keyguard.quality")
    id("keyguard.koin")
    id("keyguard.android-library")
    alias(libs.plugins.compose)
    alias(libs.plugins.kotlin.plugin.compose)
    alias(libs.plugins.kotlin.plugin.parcelize)
}

android {
    namespace = "com.artemchep.keyguard.feature.autofill.keyboard"
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.settingsDirectory.file("config/compose/stability.conf"))
}

dependencies {
    implementation(project(":common"))
    implementation(project(":feature:autofill-keyboard-presentation"))

    implementation(libs.jetbrains.compose.runtime)
    implementation(libs.jetbrains.compose.foundation)
    implementation(libs.jetbrains.compose.material3)
    implementation(libs.jetbrains.compose.components.resources)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.koin.core)
    implementation(libs.koin.compose)

    testImplementation(kotlin("test-junit"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
