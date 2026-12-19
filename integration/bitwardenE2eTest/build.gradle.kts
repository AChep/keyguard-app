import com.artemchep.keyguard.buildplugins.cargo.NativeLibraryPathArgumentProvider
import com.artemchep.keyguard.buildplugins.testing.E2eToolchain
import com.artemchep.keyguard.buildplugins.testing.forwardSystemProperties
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("keyguard.quality")
    id("keyguard.jvm-e2e")
    id("keyguard.native-crypto-consumer")
}

keyguardE2e {
    toolchain = E2eToolchain.DOCKER
}

dependencies {
    bitwardenE2eTestImplementation(project(":common"))
    bitwardenE2eTestImplementation(project(":standard:presentation"))
    bitwardenE2eTestImplementation(libs.testcontainers)
    bitwardenE2eTestImplementation(libs.ktor.ktor.client.cio)
    bitwardenE2eTestImplementation(libs.ktor.ktor.client.content.negotiation)
    bitwardenE2eTestImplementation(libs.ktor.ktor.client.websockets)
    bitwardenE2eTestImplementation(libs.ktor.ktor.serialization.kotlinx)
    bitwardenE2eTestImplementation(libs.kotlinx.coroutines.core)
    bitwardenE2eTestImplementation(libs.kotlinx.serialization.json)
}

// Exercise the same internal editor and headless screen fixture as :common tests.
kotlin.sourceSets.named("bitwardenE2eTest") {
    kotlin.srcDir(isolated.rootProject.projectDirectory.dir("common/src/commonTest/editorFixtures"))
}
val commonClasses = configurations.named("bitwardenE2eTestCompileClasspath").map { classpath ->
    classpath.incoming
        .artifactView {
            componentFilter { id ->
                id is ProjectComponentIdentifier && id.projectPath == ":common"
            }
        }
        .files
}
tasks.named<KotlinCompile>("compileBitwardenE2eTestKotlin") {
    friendPaths.from(commonClasses)
}

tasks.named<Test>("bitwardenE2eTest") {
    description = "Runs Bitwarden E2E tests against a real Vaultwarden server in Docker."
    forwardSystemProperties(listOf("keyguard.vaultwarden.image"))
}

val bitwardenE2eTestSourceSet = extensions.getByType<SourceSetContainer>().named("bitwardenE2eTest")
val nativeCryptoLibrary = configurations.named("nativeCryptoDesktopLibrary")

// The seeding CLI of server/bw/bw. It talks to a running server, so it needs no Docker.
tasks.register<JavaExec>("captureBitwardenV2Fixture") {
    group = "application"
    description = "Captures the Bitwarden account encryption v2 test fixture from a Bitwarden Lite " +
        "server. Pass the options with --args."
    classpath = bitwardenE2eTestSourceSet.get().runtimeClasspath
    mainClass.set("com.artemchep.keyguard.integration.bitwarden.cli.CaptureV2FixtureKt")
    systemProperty("slf4j.internal.verbosity", "ERROR")
    jvmArgumentProviders.add(
        NativeLibraryPathArgumentProvider("keyguard.nativeCrypto.libraryPath", nativeCryptoLibrary.get()),
    )
}

tasks.register<JavaExec>("captureBitwardenCipherFixture") {
    group = "application"
    description = "Captures the ciphers of an account of any encryption, with the key of their fields, " +
        "from a Bitwarden Lite server. Pass the options with --args."
    classpath = bitwardenE2eTestSourceSet.get().runtimeClasspath
    mainClass.set("com.artemchep.keyguard.integration.bitwarden.cli.CaptureCipherFixtureKt")
    systemProperty("slf4j.internal.verbosity", "ERROR")
    jvmArgumentProviders.add(
        NativeLibraryPathArgumentProvider("keyguard.nativeCrypto.libraryPath", nativeCryptoLibrary.get()),
    )
}

tasks.register<JavaExec>("captureBitwardenItemSendFixture") {
    group = "application"
    description = "Captures the Bitwarden item send test fixture from a Bitwarden Lite server. " +
        "Pass the options with --args."
    classpath = bitwardenE2eTestSourceSet.get().runtimeClasspath
    mainClass.set("com.artemchep.keyguard.integration.bitwarden.cli.CaptureItemSendFixtureKt")
    systemProperty("slf4j.internal.verbosity", "ERROR")
    jvmArgumentProviders.add(
        NativeLibraryPathArgumentProvider("keyguard.nativeCrypto.libraryPath", nativeCryptoLibrary.get()),
    )
}

tasks.register<JavaExec>("bw") {
    group = "application"
    description = "Creates and seeds Bitwarden accounts on a running server. Pass the command with --args."
    classpath = bitwardenE2eTestSourceSet.get().runtimeClasspath
    mainClass.set("com.artemchep.keyguard.integration.bitwarden.cli.BwCliKt")
    // No SLF4J provider is on the classpath; keep its notice off stderr.
    systemProperty("slf4j.internal.verbosity", "ERROR")
    jvmArgumentProviders.add(
        NativeLibraryPathArgumentProvider("keyguard.nativeCrypto.libraryPath", nativeCryptoLibrary.get()),
    )
}
