import com.android.build.api.dsl.KotlinMultiplatformAndroidHostTestCompilation
import com.artemchep.keyguard.buildplugins.cargo.configureNativeLibraryTests
import com.artemchep.keyguard.buildplugins.cargo.bundledAppResourcesFrom
import com.artemchep.keyguard.buildplugins.kotlin.configureComposeIosSwiftRuntime
import com.artemchep.keyguard.buildplugins.kotlin.sharedAppleMain
import com.artemchep.keyguard.buildplugins.kotlin.sharedAppleTest
import com.artemchep.keyguard.buildplugins.kotlin.sharedJvmMain
import com.artemchep.keyguard.buildplugins.kotlin.sharedJvmTest
import com.artemchep.keyguard.buildplugins.testing.benchmarkReport
import com.artemchep.keyguard.buildplugins.testing.flightRecorder
import com.artemchep.keyguard.buildplugins.testing.forwardSystemProperties
import com.artemchep.keyguard.buildplugins.testing.registerJvmBenchmark
import com.codingfeline.buildkonfig.compiler.FieldSpec.Type.BOOLEAN
import com.codingfeline.buildkonfig.compiler.FieldSpec.Type.INT
import com.codingfeline.buildkonfig.compiler.FieldSpec.Type.STRING
import com.artemchep.keyguard.buildplugins.version.keyguardVersionInfo
import org.gradle.api.tasks.testing.Test
import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.process.CommandLineArgumentProvider
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTargetWithTests
import org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType
import java.time.Duration

plugins {
    id("keyguard.koin")
    id("keyguard.kotlin-multiplatform-library")
    alias(libs.plugins.kotlin.plugin.parcelize)
    alias(libs.plugins.kotlin.plugin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.buildkonfig)
    alias(libs.plugins.sqldelight)
    alias(libs.plugins.compose)
    alias(libs.plugins.kotlin.plugin.compose)
    id("keyguard.resources-common")
    id("keyguard.native-crypto-consumer")
    id("keyguard.native-io-consumer")
    id("keyguard.native-age-consumer")
    id("keyguard.native-zxcvbn-consumer")
    id("keyguard.detekt-custom-rules")
    id("keyguard.crypto-dependency-check")
}

// The Koin plugin finds application roots by scanning sources for its entry-point names,
// and BaseApp's `koinApplication` property matches. Strict safety would then recompile
// this whole module on every build. This module builds no Koin graph; the application
// modules validate the full graph instead.
koinCompiler {
    strictSafety = false
}

// `android`/`main` covers commonMain plus androidMain; `desktop`/`main` covers commonMain plus
// desktopMain. Together they make every JVM-reachable source set checkable.
//
// Detekt registers type-resolution tasks only for JVM and Android targets, so a call site in
// appleMain or iosMain can never be analysed. verifyDetektCustomRulesCoverage fails on one
// instead, which blocks it rather than letting it go unchecked.
detektCustomRules {
    kmpCompilation(targetName = "android", compilationName = "main")
    kmpCompilation(targetName = "desktop", compilationName = "main")
    // Host-only tests do not become part of an Android artifact.
    excludeSourcePathFromCoverage("src/commonTest")
    excludeSourcePathFromCoverage("src/jvmTest")
    excludeSourcePathFromCoverage("src/desktopTest")
}

//
// Obtain the build configuration
//

val versionInfo = keyguardVersionInfo()

// Bounds a hung test. The whole desktop suite takes 8-10 minutes on a CI runner.
tasks.withType<Test>().configureEach {
    timeout.set(Duration.ofMinutes(20))
}

// Real-network tests are explicitly run by scripts/run_mtls_tests.py, which owns
// the disposable TLS servers. A missing fixture must fail, never silently skip.
val mtlsTests = providers.gradleProperty("keyguard.mtlsTests").map(String::toBoolean).getOrElse(false)
if (mtlsTests) {
    val port = providers.environmentVariable("KEYGUARD_MTLS_PORT").get()
    tasks.withType<Test>().configureEach {
        environment("KEYGUARD_MTLS_PORT", port)
        outputs.upToDateWhen { false }
    }
    tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest>().configureEach {
        environment("KEYGUARD_MTLS_PORT", port)
        environment("SIMCTL_CHILD_KEYGUARD_MTLS_PORT", port)
        outputs.upToDateWhen { false }
    }
}

// The desktop agents serve their helpers over util/agent-ipc. Only the desktop
// tests load its library, so the Android host tests never build it.
configureNativeLibraryTests(":util:agent-ipc", testTaskName = "desktopTest")

tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach {
    // Foundation file coordination requires the simulator's running system services.
    // Standalone processes cannot coordinate access to Files-provider directories.
    standalone.set(false)
}

kotlin {
    android {
        compilerOptions {
            enableCoreLibraryDesugaring = true
        }

        androidResources.enable = true

        // The convention enables the host tests; these also need the Android resources.
        compilations.withType<KotlinMultiplatformAndroidHostTestCompilation>().configureEach {
            isIncludeAndroidResources = true
        }
    }
    // Loading the Apple vault graph references the native driver even without opening a database.
    targets.withType<KotlinNativeTarget>().configureEach {
        binaries.getTest(NativeBuildType.DEBUG).linkerOpts("-lsqlite3")
    }
    // Explicit integration binaries use the same SQLCipher artifact as the apps.
    targets.withType<KotlinNativeTargetWithTests<*>>().configureEach {
        val slice = when (name) {
            "macosArm64" -> "macos-arm64_x86_64"
            "iosSimulatorArm64" -> "ios-arm64_x86_64-simulator"
            else -> null
        }
        val frameworkDir = providers.gradleProperty("sqlCipherXcframeworkDir").orNull
            ?.let { root -> slice?.let { "$root/$it" } }
        if (frameworkDir != null) {
            val mainCompilation = compilations.getByName("main")
            val sqlCipherTest = compilations.create("sqlCipherTest") {
                associateWith(mainCompilation)
                defaultSourceSet.kotlin.srcDirs("src/appleSqlCipherTest/kotlin", "src/appleTestFixtures/kotlin")
                defaultSourceSet.dependencies {
                    implementation(kotlin("test"))
                    implementation(libs.kotlinx.coroutines.test)
                }
            }
            binaries.test("sqlCipher", listOf(NativeBuildType.DEBUG)) {
                compilation = sqlCipherTest
                linkerOpts("-F$frameworkDir", "-framework", "SQLCipher", "-rpath", frameworkDir)
            }
            val sqlCipherBinary = binaries.getTest("sqlCipher", NativeBuildType.DEBUG)
            testRuns.create("sqlCipher") {
                setExecutionSourceFrom(sqlCipherBinary)
            }
            val targetSuffix = name.replaceFirstChar(Char::uppercaseChar)
            tasks.withType<Copy>().matching { it.name == "copyTestComposeResourcesFor$targetSuffix" }.configureEach {
                duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            }
        }
    }

    targets.withType<KotlinNativeTarget>().configureEach {
        compilations.getByName("main").cinterops.create("backupPosix") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/backupPosix.def"))
        }
    }

    compilerOptions.optIn.addAll(
        "androidx.compose.animation.ExperimentalAnimationApi",
        "androidx.compose.material.ExperimentalMaterialApi",
        "androidx.compose.foundation.ExperimentalFoundationApi",
        "androidx.compose.foundation.layout.ExperimentalLayoutApi",
        "androidx.compose.material3.ExperimentalMaterial3Api",
    )

    sourceSets {
        getByName("commonMain") {
            dependencies {
                implementation(project(":standard:presentation"))
                implementation(project(":feature:passkey-hybrid-presentation"))
                implementation(libs.jetbrains.compose.runtime)
                implementation(libs.jetbrains.compose.foundation)
                implementation(libs.jetbrains.compose.material)
                implementation(libs.jetbrains.compose.material3)
                api(libs.jetbrains.compose.material.icons.extended)
                implementation(libs.jetbrains.compose.ui.tooling.preview)
                api(libs.jetbrains.compose.components.resources)
                api(libs.kotlin.stdlib)
                implementation(libs.kotlinx.atomicfu)
                api(libs.kotlinx.coroutines.core)
                api(libs.kotlinx.collections.immutable)
                api(libs.kotlinx.datetime)
                api(libs.kotlinx.io.core)
                api(libs.kotlinx.serialization.json)
                api(libs.kotlinx.serialization.cbor)
                api(libs.kotlinx.serialization.protobuf)
                api(libs.arrow.arrow.cache4k)
                api(libs.arrow.arrow.core)
                api(libs.arrow.arrow.functions)
                api(libs.arrow.arrow.optics)
                api(libs.koin.core)
                implementation(libs.koin.compose)
                api(libs.androidx.lifecycle.common)
                api(libs.androidx.lifecycle.runtime)
                api(libs.androidx.lifecycle.runtime.compose)
                api(libs.ktor.ktor.client.core)
                api(libs.ktor.ktor.client.logging)
                api(libs.ktor.ktor.client.content.negotiation)
                api(libs.ktor.ktor.client.websockets)
                api(libs.ktor.ktor.serialization.kotlinx)
                implementation(project(":util:encoding"))
                api(project(":util:foundation"))
                api(project(":util:io"))
                api(project(":util:zxcvbn"))
                api(project(":util:zip"))
                api(project(":util:age"))
                api(project(":util:kdbx"))
                api(project(":util:crypto"))
                api(project(":feature:p2p-sync"))
                api(project(":feature:native-account"))
                api(project(":feature:agent-setup"))
                implementation(project(":util:csv"))
                implementation(project(":util:gzip"))
                implementation(libs.squareup.okio)
                implementation(project(":util:messagepack"))
                implementation(project(":util:network-cost"))
                api(project(":feature:cli"))
                api(project(":feature:environments"))
                api(project(":feature:browser-extension"))
                implementation(project(":feature:vault-sharing"))
                api(project(":util:dns"))
                api(project(":util:googledrive"))
                api(project(":util:s3"))
                api(project(":util:signalr"))
                api(project(":util:webdav"))
                api(project(":util:webauthn"))
                api(project(":util:yubikey"))
                api(project(":util:fido2"))
                api(project(":util:planeta"))
                api(libs.coil3.coil.compose)
                api(libs.coil3.coil.network.ktor3)
                api(libs.cash.sqldelight.coroutines.extensions)
                api(libs.devsrsouza.feather)
                api(libs.haze.core)
                api(libs.haze.blur)
                api(libs.ksoup.html)
                api(libs.snipme.highlights)
                api(libs.kdroidfilter.platformtools.darkmodedetector)
            }
        }
        // html-text-material3 does not publish macOS klibs; the HtmlText
        // composable is provided via expect/actual instead (macOS gets a
        // plain-text fallback in macosMain).

        // Shared by the JVM and Apple tests. Tests that need the JVM go to `jvmTest`.
        getByName("commonTest") {
            kotlin.srcDir("src/commonTest/editorFixtures")
            dependencies {
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.ktor.ktor.client.mock)
            }
        }

        sharedJvmTest(name = "jvmTest").dependencies {
            implementation(libs.bouncycastle.bcpkix)
            implementation(libs.bouncycastle.bcpg)
            implementation(libs.bouncycastle.bcprov)
        }

        sharedAppleMain()
        // Both Compose desktop and Apple use Skia to decode imported icons.
        getByName("appleMain").kotlin.srcDir("src/skiaMain/kotlin")
        getByName("desktopMain").kotlin.srcDir("src/skiaMain/kotlin")
        getByName("appleMain").dependencies {
            api(libs.ionspin.bignum)
            api(libs.cash.sqldelight.native.driver)
            api(libs.ktor.ktor.client.darwin)
        }
        getByName("iosMain").dependencies {
            api(libs.html.text)
        }

        sharedAppleTest()
        // Android host tests have SDK stubs, so exercise bitmap decoding on the Skia targets.
        getByName("appleTest").kotlin.srcDir("src/skiaTest/kotlin")
        getByName("desktopTest").kotlin.srcDir("src/skiaTest/kotlin")
        getByName("appleTest").kotlin.srcDir("src/appleTestFixtures/kotlin")
        if (mtlsTests) {
            getByName("appleTest").kotlin.srcDirs("src/mtlsTest/kotlin", "src/mtlsAppleTest/kotlin")
            getByName("desktopTest").kotlin.srcDirs(
                "src/mtlsTest/kotlin", "src/mtlsJvmTest/kotlin", "src/mtlsDesktopTest/kotlin",
            )
        }

        getByName("androidHostTest") {
            kotlin.srcDir("src/androidUnitTest/kotlin")
            // The contracts of the Termux helpers, fixtures/, which their
            // Rust tests check as well.
            resources.srcDir("../commonAgent/android-bridge/tests")
        }

        getByName("desktopTest") {
            // The network proxy contract, which the Android app's
            // instrumented tests run on the Android socket stack too.
            kotlin.srcDir("src/networkProxyJvmTest/kotlin")
            // The golden fixtures of the agents' private channels, fixtures/,
            // which their Rust tests check as well.
            resources.srcDir("../commonSshAgent/proto")
            resources.srcDir("../commonGpgAgent/proto")
            resources.srcDir("../desktopCliAgent/proto")
            resources.srcDir("../commonAgent/android-bridge/tests")
            // The Noise vectors of the browser extension protocol, which the
            // Rust and TypeScript tests read as well.
            resources.srcDir("../browserExtension/protocol/vectors")
            resources.srcDir("../browserExtension/protocol/compatibility")
            dependencies {
                // The backup tests inspect the archives the repository wrote
                // with zip4j's own reader, independently of `util/zip`.
                implementation(libs.lingala.zip4j)
                // Keyboard scene tests route Escape to Back, as a desktop window does.
                implementation(libs.androidx.navigationevent.compose)
                // The relay tests run a real WebSocket against a local server.
                implementation(project.dependencies.platform(libs.squareup.okhttp.bom))
                implementation(libs.squareup.mockwebserver)
            }
        }

        sharedJvmMain().dependencies {
            api(libs.html.text)
            implementation(libs.kdrag0n.colorkt)
            implementation(libs.kyant0.m3color)
            implementation(libs.commons.codec)
            implementation(libs.halilibo.richtext.ui.material3)
            implementation(libs.halilibo.richtext.commonmark)
            implementation(libs.halilibo.richtext.markdown)
            implementation(libs.google.zxing.core)
            implementation(project.dependencies.platform(libs.squareup.okhttp.bom))
            implementation(libs.squareup.okhttp)
            implementation(libs.squareup.logging.interceptor)
            api(libs.ktor.ktor.client.okhttp)
        }

        getByName("desktopMain") {
            dependencies {
                api(project(":util:agent-ipc"))
                api(project(":util:windows-passkeys"))
                implementation(libs.kotlinx.coroutines.swing)
                implementation(libs.google.zxing.javase)
                implementation(libs.harawata.appdirs)
                implementation(libs.icu4j)
                implementation(libs.directory.watcher)
                implementation(libs.commons.lang3)
                implementation(libs.java.jna)
                val sqldelight = libs.cash.sqldelight.sqlite.driver.get()
                    .let { "${it.module}:${it.versionConstraint.requiredVersion}" }
                api(sqldelight) {
                    exclude(group = "org.xerial")
                }
                api(libs.mayakapps.window.styler)
                api(libs.vinceglb.filekit.core)
                api(libs.vinceglb.filekit.dialogs)
                api(libs.vinceglb.filekit.compose)
                api(libs.willena.sqlite.jdbc)
                api(project(":desktopLibJvm"))
            }
        }
        getByName("androidMain") {
            dependencies {
                implementation(libs.yubico.yubikit.fido.ui)
                api(project(":androidLibAutofill"))
                api(project.dependencies.platform(libs.firebase.bom.get()))
                api(libs.firebase.analytics)
                api(libs.firebase.crashlytics)
                api(libs.achep.bindin)
                api(libs.androidx.activity.compose)
                // Activity and Compose bring 1.1, which crashes if a popup
                // closes during a Back gesture. 1.2 ignores a removed input.
                implementation(libs.androidx.navigationevent.compose)
                api(libs.androidx.appcompat)
                api(libs.androidx.autofill)
                api(libs.androidx.biometric)
                api(libs.androidx.browser)
                implementation(libs.androidx.webkit)
                api(libs.androidx.core.ktx)
                api(libs.androidx.core.splashscreen)
                api(libs.androidx.core.shortcuts)
                api(libs.androidx.credentials)
                api(libs.androidx.credentials.providerevents)
                api(libs.androidx.datastore)
                api(libs.androidx.lifecycle.livedata.ktx)
                api(libs.androidx.lifecycle.process)
                api(libs.androidx.lifecycle.runtime.ktx)
                api(libs.androidx.lifecycle.viewmodel.ktx)
                // We don't use Room. WorkManager does, internally; this pins its
                // Room to a newer version than the one WorkManager declares.
                implementation(libs.androidx.room.runtime)
                api(libs.androidx.security.crypto.ktx)
                api(libs.androidx.work.runtime)
                api(libs.androidx.work.runtime.ktx)
                api(libs.androidx.profileinstaller)
                api(libs.android.billing.ktx)
                api(libs.android.billing)
                api(libs.google.accompanist.drawablepainter)
                api(libs.androidx.wear.remote.interactions)
                api(libs.google.play.services.wearable)
                api(libs.google.accompanist.permissions)
                api(libs.google.play.review.ktx)
                api(libs.google.play.services.base)
                api(project.dependencies.platform(libs.squareup.okhttp.bom))
                api(libs.squareup.okhttp)
                api(libs.squareup.logging.interceptor)
                api(libs.sqlcipher.android)
                api(libs.kotlinx.coroutines.android)
                implementation(libs.koin.android)
                api(libs.cash.sqldelight.android.driver)
                api(libs.osipxd.security.crypto.datastore.preferences)
                api(libs.fredporciuncula.flow.preferences)
            }
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "com.artemchep.keyguard.res"
    generateResClass = always
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.settingsDirectory.file("config/compose/stability.conf"))
}

// Generate KSP code for the common code:
// https://github.com/google/ksp/issues/567
val compileKotlinRegex = "^compile.*(Android|Kotlin).*".toRegex()
val kspKotlinRegex = "^ksp.*(Android|Kotlin).*".toRegex()
tasks.configureEach {
    val kspCommonTaskName = "kspCommonMainKotlinMetadata"
    if (kspCommonTaskName == name) {
        return@configureEach
    }
    if (compileKotlinRegex.matches(name) || kspKotlinRegex.matches(name)) {
        dependsOn(kspCommonTaskName)
    }
}
kotlin.compilerOptions.freeCompilerArgs.addAll(
    "-P",
    "plugin:org.jetbrains.kotlin.parcelize:additionalAnnotation=com.artemchep.keyguard.platform.parcelize.LeParcelize",
)
kotlin.sourceSets.commonMain {
    kotlin.srcDir("build/generated/ksp/metadata/commonMain/kotlin")
}

registerJvmBenchmark(
    "editorBenchmark",
    "Measures editor latency, thread allocations, draft persistence and lifecycle retention.",
    "com.artemchep.keyguard.feature.editor.benchmark.*",
) {
    forwardSystemProperties(
        listOf("keyguard.editor.benchmark.warmup", "keyguard.editor.benchmark.samples"),
    )
    benchmarkReport(
        "keyguard.editor.benchmark.output",
        layout.buildDirectory.file("reports/editor/benchmark.csv"),
        clearExisting = true,
    )
}

val vaultSearchBenchmarkProperties = listOf(
    "keyguard.vault-search.benchmark.warmup-iterations",
    "keyguard.vault-search.benchmark.measurement-iterations",
)

registerJvmBenchmark(
    "vaultSearchBenchmark",
    "Runs the vault search JVM benchmark suite from desktopTest.",
    "com.artemchep.keyguard.feature.home.vault.search.benchmark.*",
) {
    forwardSystemProperties(vaultSearchBenchmarkProperties)
    benchmarkReport(
        "keyguard.vault-search.benchmark.output",
        layout.buildDirectory.file("reports/vault-search/benchmark.csv"),
        clearExisting = true,
    )
}

registerJvmBenchmark(
    "vaultSearchProfile",
    "Profiles Vault search CPU and allocation pressure with Java Flight Recorder.",
    "com.artemchep.keyguard.feature.home.vault.search.benchmark.*",
) {
    forwardSystemProperties(vaultSearchBenchmarkProperties)
    benchmarkReport(
        "keyguard.vault-search.benchmark.output",
        layout.buildDirectory.file("reports/vault-search/profile-benchmark.csv"),
        clearExisting = true,
    )
    flightRecorder(layout.buildDirectory.file("reports/vault-search/vault-search-profile.jfr"), clearExisting = true)
}

registerJvmBenchmark(
    "bitwardenCryptoBenchmark",
    "Runs the Bitwarden BC-vs-native crypto JVM benchmark suite from desktopTest.",
    "com.artemchep.keyguard.crypto.benchmark.*",
)
registerJvmBenchmark(
    "cipherSnapshotBenchmark",
    "Runs the cipher snapshot loading JVM benchmark suite from desktopTest.",
    "com.artemchep.keyguard.provider.bitwarden.usecase.benchmark.*",
)
registerJvmBenchmark(
    "tldServiceBenchmark",
    "Runs the TLD service JVM benchmark suite from desktopTest.",
    "com.artemchep.keyguard.common.service.tld.impl.benchmark.*",
)

val watchtowerBenchmarkProperties = listOf(
    "keyguard.watchtower.benchmark.case",
    "keyguard.watchtower.benchmark.corpus-size",
    "keyguard.watchtower.benchmark.service-count",
    "keyguard.watchtower.benchmark.warmup-iterations",
    "keyguard.watchtower.benchmark.measurement-iterations",
)

tasks.named<Test>("desktopTest") {
    val stress = providers.environmentVariable("KEYGUARD_WATCHTOWER_STRESS").getOrElse("0")
    inputs.property("KEYGUARD_WATCHTOWER_STRESS", stress)
    environment("KEYGUARD_WATCHTOWER_STRESS", stress)

    // The optional interop test also exercises a running relay and the TypeScript client.
    val relayPort = providers.environmentVariable("KEYGUARD_TEST_RELAY_PORT").orNull
    inputs.property("KEYGUARD_TEST_RELAY_PORT", relayPort.orEmpty())
    if (relayPort != null) {
        val receiver = providers.environmentVariable("KEYGUARD_TEST_RECEIVER_UI").getOrElse("")
        inputs.property("KEYGUARD_TEST_RECEIVER_UI", receiver)
        environment("KEYGUARD_TEST_RELAY_PORT", relayPort)
        environment("KEYGUARD_TEST_RECEIVER_UI", receiver)
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("Uses a live relay") { true }
    }

    // 1: each native statement snapshot a store takes is compared with a load of its own.
    val snapshotsVerify = providers.environmentVariable("KEYGUARD_NATIVE_SNAPSHOTS_VERIFY").getOrElse("0")
    inputs.property("KEYGUARD_NATIVE_SNAPSHOTS_VERIFY", snapshotsVerify)
    environment("KEYGUARD_NATIVE_SNAPSHOTS_VERIFY", snapshotsVerify)

    // 1: the tests save the screens they draw under build/, for a person to look at.
    val images = providers.environmentVariable("KEYGUARD_TEST_IMAGES").getOrElse("0")
    inputs.property("KEYGUARD_TEST_IMAGES", images)
    environment("KEYGUARD_TEST_IMAGES", images)
}

registerJvmBenchmark(
    "watchtowerBenchmark",
    "Benchmarks every Watchtower check on the JVM.",
    "com.artemchep.keyguard.common.usecase.impl.benchmark.WatchtowerBenchmarkTest",
) {
    forwardSystemProperties(watchtowerBenchmarkProperties)
    benchmarkReport("keyguard.watchtower.benchmark.output", layout.buildDirectory.file("reports/watchtower/benchmark.csv"))
}

registerJvmBenchmark(
    "watchtowerProfile",
    "Profiles every Watchtower check and writes a Java Flight Recorder capture.",
    "com.artemchep.keyguard.common.usecase.impl.benchmark.WatchtowerBenchmarkTest",
) {
    forwardSystemProperties(watchtowerBenchmarkProperties)
    benchmarkReport("keyguard.watchtower.benchmark.output", layout.buildDirectory.file("reports/watchtower/profile-benchmark.csv"))
    flightRecorder(layout.buildDirectory.file("reports/watchtower/watchtower-profile.jfr"))
}

val cipherUrlCheckBenchmarkProperties = listOf(
    "keyguard.cipher-url-check.benchmark.case",
    "keyguard.cipher-url-check.benchmark.operation-count",
    "keyguard.cipher-url-check.benchmark.warmup-iterations",
    "keyguard.cipher-url-check.benchmark.measurement-iterations",
)

registerJvmBenchmark(
    "cipherUrlCheckBenchmark",
    "Benchmarks every CipherUrlCheckImpl match mode on diverse JVM inputs.",
    "com.artemchep.keyguard.common.usecase.impl.benchmark.CipherUrlCheckBenchmarkTest",
) {
    forwardSystemProperties(cipherUrlCheckBenchmarkProperties)
    benchmarkReport("keyguard.cipher-url-check.benchmark.output", layout.buildDirectory.file("reports/cipher-url-check/benchmark.csv"))
}

registerJvmBenchmark(
    "cipherUrlCheckProfile",
    "Profiles CipherUrlCheckImpl and writes a Java Flight Recorder capture.",
    "com.artemchep.keyguard.common.usecase.impl.benchmark.CipherUrlCheckBenchmarkTest",
) {
    forwardSystemProperties(cipherUrlCheckBenchmarkProperties)
    benchmarkReport("keyguard.cipher-url-check.benchmark.output", layout.buildDirectory.file("reports/cipher-url-check/profile-benchmark.csv"))
    flightRecorder(layout.buildDirectory.file("reports/cipher-url-check/cipher-url-check-profile.jfr"))
}

// Not a benchmark: the same isolated JVM task writes the Keyguard export
// of the import corpus, see src/desktopTest/resources/import-corpus/README.md.
registerJvmBenchmark(
    "importCorpusKeyguard",
    "Writes the Keyguard export of the import corpus into the desktopTest resources.",
    "com.artemchep.keyguard.common.service.imports.corpus.*",
) {
    systemProperty(
        "keyguard.import-corpus.output",
        layout.projectDirectory.dir("src/desktopTest/resources/import-corpus").asFile.absolutePath,
    )
    systemProperty("keyguard.import-corpus.version", libs.versions.appVersionName.get())
}

// Not a benchmark: makes the native account's fixture again, on purpose
// only, see NativeAccountFixtureDumpTool in desktopTest.
registerJvmBenchmark(
    "nativeAccountFixture",
    "Writes the native account fixture into the desktopTest resources.",
    "com.artemchep.keyguard.provider.nativeaccount.NativeAccountFixtureDumpTool",
) {
    systemProperty(
        "keyguard.native-account.fixture.output",
        layout.projectDirectory.dir("src/desktopTest/resources").asFile.absolutePath,
    )
}

registerJvmBenchmark(
    "nativeAccountTimings",
    "Prints how long a native account's save, purge and rebuild hold the vault's lock.",
    "com.artemchep.keyguard.provider.nativeaccount.NativeAccountTimingsTest",
) {
    systemProperty("keyguard.native-account.timings", "true")
}

registerJvmBenchmark(
    "nativeNetworkBenchmark",
    "Measures native account progress and traffic during slow and interrupted sessions.",
    "com.artemchep.keyguard.provider.nativeaccount.network.NativeNetworkBenchmark",
) {
    benchmarkReport("keyguard.native-network.report", layout.buildDirectory.file("reports/native-network/windows.csv"))
    forwardSystemProperties(
        listOf("keyguard.native-network.samples", "keyguard.native-network.seeds", "keyguard.native-network.first-seed"),
    )
    timeout.set(Duration.ofMinutes(40))
}

registerJvmBenchmark(
    "nativeArrivalTimings",
    "Prints how long an arrival of entries from another device holds the vault's lock.",
    "com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivalTimingsTest",
) {
    systemProperty("keyguard.native-account.timings", "true")
    // Two whole first syncs of an account of 40,000 entries, beside the account's making.
    timeout.set(Duration.ofMinutes(25))
}

registerJvmBenchmark(
    "nativeShareTimings",
    "Prints how long a host's first hand-over of a collection to a guest's device holds the vault's lock.",
    "com.artemchep.keyguard.provider.nativeaccount.share.NativeShareTimingsTest",
) {
    systemProperty("keyguard.native-account.timings", "true")
    // One first sync of a collection of 20,000 entries, beside the account's making.
    timeout.set(Duration.ofMinutes(25))
}

registerJvmBenchmark(
    "nativeStatementTimings",
    "Prints how long a host's signing and a guest's taking of each kind of statement hold the vault's lock.",
    "com.artemchep.keyguard.provider.nativeaccount.share.NativeStatementTimingsTest",
) {
    systemProperty("keyguard.native-account.timings", "true")
    benchmarkReport("keyguard.native-statement.report", layout.buildDirectory.file("reports/native-statement-timings.md"))
    forwardSystemProperties(
        listOf(
            "keyguard.native-statement.items",
            "keyguard.native-statement.entries",
            "keyguard.native-statement.repeat",
        ),
    )
    // A first sync of a collection of 40,000 entries, beside the account's making, then each kind's rounds.
    timeout.set(Duration.ofMinutes(40))
}

registerJvmBenchmark(
    "nativeStatementDelta",
    "Measures what a session sends when two devices' statements differ, over simulated networks.",
    "com.artemchep.keyguard.provider.nativeaccount.network.NativeStatementDeltaBenchmark",
) {
    benchmarkReport("keyguard.native-delta.report", layout.buildDirectory.file("reports/native-statement-delta/sessions.csv"))
    // The roster is the history benchmark's generated account, kept between runs in the same place.
    systemProperty(
        "keyguard.native-history.cache",
        layout.buildDirectory.dir("native-history").get().asFile.absolutePath,
    )
    forwardSystemProperties(
        listOf(
            "keyguard.native-delta.roster",
            "keyguard.native-delta.accounts",
            "keyguard.native-delta.profiles",
            "keyguard.native-delta.histories",
        ),
    )
    // Each bundle the roster's guest judges loads its whole history of 16 MiB of statements.
    maxHeapSize = "4g"
    timeout.set(Duration.ofMinutes(60))
}

registerJvmBenchmark(
    "relayForwardBenchmark",
    "Measures relay-forwarded streams against the production relay's limits at several round trips.",
    "com.artemchep.keyguard.provider.keyguard.transport.RelayForwardBenchmark",
) {
    benchmarkReport("keyguard.relay-forward.report", layout.buildDirectory.file("reports/relay-forward-benchmark.md"))
    forwardSystemProperties(listOf("keyguard.relay-forward.rtts", "keyguard.relay-forward.mib"))
    timeout.set(Duration.ofMinutes(30))
}

registerJvmBenchmark(
    "nativeHistoryBenchmark",
    "Measures a native account's statements at 16, 64 and 128 MiB, and extrapolates 256 MiB.",
    "com.artemchep.keyguard.provider.nativeaccount.history.NativeHistoryBenchmarkTest",
) {
    systemProperty("keyguard.native-history.benchmark", "true")
    // The generated accounts, kept between runs: signing 128 MiB of statements takes minutes.
    systemProperty(
        "keyguard.native-history.cache",
        layout.buildDirectory.dir("native-history").get().asFile.absolutePath,
    )
    benchmarkReport("keyguard.native-history.report", layout.buildDirectory.file("reports/native-history-benchmark.md"))
    forwardSystemProperties(
        listOf(
            "keyguard.native-history.sizes",
            "keyguard.native-history.peers",
            "keyguard.native-history.install-mib",
            // `mailbox`: the mailbox's rows alone, (h) to (j); `pairing`: the pairing's alone, (e).
            "keyguard.native-history.only",
            "keyguard.native-history.leave-minutes",
            // Round trips of (e) over the relay, in milliseconds, such as `100,300`.
            "keyguard.native-history.relay-rtts",
        ),
    )
    // A load of 128 MiB of statements is several hundred MiB of heap, and peers load at once.
    maxHeapSize = "12g"
    timeout.set(Duration.ofHours(6))
}

// See:
// https://kotlinlang.org/docs/ksp-multiplatform.html#compilation-and-processing
dependencies {
    // Adds KSP generated code to the common module, therefore
    // to each of the platform.
    add("kspCommonMainMetadata", libs.arrow.arrow.optics.ksp.plugin)
    add("coreLibraryDesugaring", libs.android.desugarjdklibs)
}

enum class BuildType {
    DEV,
    RELEASE,
}

fun googleDriveProperty(name: String): String = providers.gradleProperty(name)
    .orNull
    ?.trim()
    .orEmpty()

buildkonfig {
    packageName = "com.artemchep.keyguard.build"

    defaultConfigs {
        buildConfigField(STRING, "buildType", BuildType.DEV.name)
        buildConfigField(STRING, "buildDate", versionInfo.buildDate)
        buildConfigField(STRING, "buildRef", versionInfo.buildRef)
        buildConfigField(STRING, "versionName", versionInfo.marketingVersion)
        buildConfigField(INT, "versionCode", versionInfo.logicalVersion.toString())
        // The Google OAuth clients of official builds. Without them, Google
        // Drive is not available. Set them in ~/.gradle/gradle.properties, or
        // as ORG_GRADLE_PROJECT_ variables in CI. Google does not treat the
        // secret of a desktop client as confidential.
        buildConfigField(STRING, "googleDriveDesktopClientId", googleDriveProperty("googleDriveDesktopClientId"))
        buildConfigField(STRING, "googleDriveDesktopClientSecret", googleDriveProperty("googleDriveDesktopClientSecret"))
        // The iOS client, which the iOS and macOS apps share.
        buildConfigField(STRING, "googleDriveAppleClientId", googleDriveProperty("googleDriveAppleClientId"))
        // Google's file picker, which opens files that Keyguard did not
        // create: a browser key of the Picker API, and the number of the
        // Cloud project of the clients above.
        buildConfigField(STRING, "googleDrivePickerApiKey", googleDriveProperty("googleDrivePickerApiKey"))
        buildConfigField(STRING, "googleDrivePickerAppId", googleDriveProperty("googleDrivePickerAppId"))
        // Off: the Drive API Terms of Service require Google's written consent
        // to back up an app's content to Drive. Set it in
        // ~/.gradle/gradle.properties to try Drive backups in a dev build.
        buildConfigField(BOOLEAN, "googleDriveBackupsEnabled", googleDriveProperty("googleDriveBackupsEnabled").toBoolean().toString())
    }
    defaultConfigs("release") {
        buildConfigField(STRING, "buildType", BuildType.RELEASE.name)
    }
}

sqldelight {
    val srcDirPrefix = "src/commonMain"
    databases {
        create("Database") {
            packageName.set("com.artemchep.keyguard.data")
            srcDirs.setFrom("$srcDirPrefix/sqldelight")
        }

        // This is a database that we use to pull data from to offer autofill suggestions
        // before a user has unlocked the vault.
        create("DatabaseExposed") {
            packageName.set("com.artemchep.keyguard.dataexposed")
            srcDirs.setFrom("$srcDirPrefix/sqldelightExposed")
        }

        // The journal of attachment downloads. It's encrypted with the device
        // key, not the master key, so it opens while the vault is locked.
        create("DatabaseDownload") {
            packageName.set("com.artemchep.keyguard.datadownload")
            srcDirs.setFrom("$srcDirPrefix/sqldelightDownload")
        }
    }
    linkSqlite.set(false)
}

// The common source set contains KSP output. Keep ktlint's read of that source ordered after
// generation so Gradle can validate the task graph deterministically.
tasks.named {
    it == "runKtlintCheckOverCommonMainSourceSet" ||
        it == "runKtlintFormatOverCommonMainSourceSet"
}.configureEach {
    mustRunAfter("kspCommonMainKotlinMetadata")
}

// Preserve the existing SSH dependency-check entry point used by CI.
tasks.register("checkSshjDependencies") {
    group = "verification"
    description = "Compatibility alias for the root crypto dependency policy."
    dependsOn("checkBouncyCastleProductionDependencies")
}

configureComposeIosSwiftRuntime()

// This opt-in UI host exercises the production modifier without bootstrapping a vault.
val attachmentDragProbeResources = bundledAppResourcesFrom(":desktopLibNative")
val desktopTestCompilation = kotlin.targets.getByName("desktop").compilations.getByName("test")
class AttachmentDragProbeArguments(
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val resources: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments(): List<String> {
        val library = resources.singleFile.walkTopDown().single { it.isFile && it.name == "keyguard-lib" }
        return listOf("-Dcompose.application.resources.dir=${library.parentFile.absolutePath}")
    }
}
tasks.register<JavaExec>("attachmentDragMacProbe") {
    group = "verification"
    description = "Shows the synthetic Compose macOS file-promise drag probe."
    dependsOn(desktopTestCompilation.compileTaskProvider)
    classpath = files(desktopTestCompilation.output.allOutputs, desktopTestCompilation.runtimeDependencyFiles)
    mainClass.set("com.artemchep.keyguard.feature.dragout.DragOutMacProbeKt")
    jvmArgs("-Xcheck:jni")
    jvmArgumentProviders.add(AttachmentDragProbeArguments(attachmentDragProbeResources))
}

// Draws Compose previews, drafts and the design catalog to build/reports/design,
// see .agents/skills/design-screen/SKILL.md.
tasks.register<JavaExec>("renderDesign") {
    group = "verification"
    description = "Draws composables at several window sizes. Pass their names with --args."
    dependsOn(desktopTestCompilation.compileTaskProvider)
    classpath = files(desktopTestCompilation.output.allOutputs, desktopTestCompilation.runtimeDependencyFiles)
    mainClass.set("com.artemchep.keyguard.design.RenderDesignKt")
    systemProperty("java.awt.headless", "true")
}
