import com.artemchep.keyguard.buildplugins.cargo.configureNativeLibraryTests

plugins {
    id("keyguard.quality")
    id("keyguard.kotlin-multiplatform-library")
    id("keyguard.compose-free")
}

// The byte format's tests with real cryptography run the native library on the JVM, through
// a test-only adapter. The module itself depends on nothing of the app.
configureNativeLibraryTests(":util:crypto", testTaskName = "desktopTest")

kotlin {
    sourceSets {
        // An item's body is JSON: the module reads and writes it as
        // `kotlinx.serialization.json` values, which its functions take and give, and knows
        // nothing of the app's model.
        getByName("commonMain") {
            dependencies {
                api(libs.kotlinx.serialization.json)
            }
        }
        getByName("desktopTest") {
            dependencies {
                implementation(project(":util:crypto"))
            }
        }
    }
}

// The replay reads the histories the Python model wrote out, and the codec's tests the
// format's vectors. A file tree is an input that may be missing, so that the test itself
// fails and says the directory is missing.
val modelTraces = layout.projectDirectory.dir("reference/model/traces")
val formatVectors = layout.projectDirectory.dir("reference/format")

tasks.named<Test>("desktopTest") {
    inputs.files(fileTree(modelTraces))
        .withPropertyName("modelTraces")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree(formatVectors) { include("vectors.json") })
        .withPropertyName("formatVectors")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("keyguard.nativeAccount.traces", modelTraces.asFile.absolutePath)
    systemProperty("keyguard.nativeAccount.vectors", formatVectors.asFile.absolutePath)
    testLogging {
        showStandardStreams = true
    }
}
