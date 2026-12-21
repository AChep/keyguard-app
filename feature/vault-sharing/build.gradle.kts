plugins {
    id("keyguard.quality")
    id("keyguard.kotlin-multiplatform-library")
    id("keyguard.compose-free")
    alias(libs.plugins.kotlin.plugin.serialization)
}

kotlin {
    sourceSets {
        getByName("commonMain").dependencies {
            implementation(libs.kotlinx.serialization.json)
        }
        getByName("desktopTest").resources.srcDir("protocol")
    }
}
