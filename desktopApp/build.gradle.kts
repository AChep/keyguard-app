import com.artemchep.keyguard.buildplugins.apple.CodesignAction
import com.artemchep.keyguard.buildplugins.cargo.bundledAppResourcesFrom
import com.artemchep.keyguard.buildplugins.cargo.detectHostPlatform
import com.artemchep.keyguard.buildplugins.cargo.isLinux
import com.artemchep.keyguard.buildplugins.cargo.msixArchitecture
import com.artemchep.keyguard.buildplugins.cargo.tarballSuffix
import com.artemchep.keyguard.buildplugins.resources.ResourcesCommonExtension
import com.artemchep.keyguard.buildplugins.resources.macBundleLocalizationsPlistXml
import groovy.xml.XmlUtil
import java.util.UUID
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.Sync
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.jvm.toolchain.JvmVendorSpec
import org.jetbrains.compose.desktop.application.dsl.AotMode
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import org.jetbrains.compose.desktop.application.tasks.AbstractNotarizationTask

plugins {
    id("keyguard.application-root")
    id("keyguard.crypto-dependency-check")
    alias(libs.plugins.compose)
    alias(libs.plugins.kotlin.plugin.compose)
    id("keyguard.kotlin-multiplatform")
}

kotlin {
    // The convention picks the JDK version; the desktop app also needs JetBrains Runtime.
    jvmToolchain {
        vendor.set(JvmVendorSpec.JETBRAINS)
    }
    jvm()
    sourceSets {
        getByName("jvmMain") {
            dependencies {
                implementation(libs.androidx.navigationevent.compose)
                implementation(libs.koin.core)
                implementation(libs.koin.compose)
                implementation(libs.jetbrains.compose.runtime)
                implementation(libs.jetbrains.compose.foundation)
                implementation(libs.jetbrains.compose.material)
                implementation(libs.jetbrains.compose.material3)
                implementation(libs.jetbrains.compose.material.icons.extended)
                implementation(libs.jetbrains.compose.components.resources)
                implementation(libs.nucleusframework.tray)
                implementation(libs.kotlin.stdlib)
                implementation(project.dependencies.platform(libs.squareup.okhttp.bom))
                implementation(libs.squareup.okhttp)
                implementation(project(":util:crypto"))
                implementation(project(":util:instance"))
                implementation(project(":util:webrtc"))
                implementation(project(":feature:p2p-webrtc"))
                implementation(project(":util:launch-at-login"))
                implementation(project(":standard:presentation"))
                implementation(project(":util:windows-passkeys"))
                implementation(project(":common"))
            }
        }
        getByName("jvmTest") {
            dependencies {
                implementation(libs.kotlinx.coroutines.test)
            }
        }
    }
}

tasks.withType<Test>().configureEach {
    // Do not reuse a headless test result in the lane that requires actual windows.
    inputs.property("requiredGui", providers.environmentVariable("KEYGUARD_REQUIRE_GUI_TESTS").orElse("0"))
}

val appId = "com.artemchep.keyguard"

val hostPlatform = detectHostPlatform()

val executableAppResourceNames = setOf(
    "keyguard-ssh-agent",
    "keyguard-gpg-agent",
    "keyguard-cli-agent",
    "keyguard",
    "keyguard-browser-host",
    "keyguard-lib",
)

val bundledAppResources = bundledAppResourcesFrom(
    *listOfNotNull(
        ":util:instance",
        ":util:launch-at-login",
        ":util:network-cost",
        // The passkey provider exists only on Windows; elsewhere the library is never loaded.
        ":util:windows-passkeys".takeIf { hostPlatform.isWindows },
        ":util:yubikey",
        ":util:fido2",
        ":desktopSshAgent",
        ":desktopGpgAgent",
        // The agent accepts only the keyguard CLI bundled next to it.
        ":desktopCliAgent",
        ":desktopCli",
        // The browser extension's connector, also accepted only when bundled next to the agent.
        ":desktopBrowserHost",
        ":desktopLibNative",
        // The private channel between the app and its agent helpers.
        ":util:agent-ipc",
        ":util:crypto",
        ":util:io",
        ":util:zxcvbn",
        ":util:age",
        // Device-to-device sync.
        ":util:webrtc",
    ).toTypedArray(),
)

val jdkVersion = libs.versions.jdk.get().toInt()
val jbrLauncher = extensions.getByType<JavaToolchainService>().launcherFor {
    languageVersion.set(JavaLanguageVersion.of(jdkVersion))
    vendor.set(JvmVendorSpec.JETBRAINS)
}

val macExtraPlistKeys = macBundleLocalizationsPlistXml(
    resourcesDir = layout.settingsDirectory.dir("common/" + ResourcesCommonExtension.DEFAULT_COMPOSE_RESOURCES_PATH),
)

val bundledAppResourcesDir = layout.buildDirectory.dir("app-resources")

// The BuildKonfig flavor: anything but "release" builds the DEV app.
val isReleaseFlavor = providers.gradleProperty("buildkonfig.flavor")
    .map { it == "release" }
    .orElse(false)

val prepareBundledAppResources = tasks.register<Sync>("prepareBundledAppResources") {
    from(bundledAppResources)
    // The keyguard-dev-build marker, next to the bundled executables on every OS.
    // On macOS a DEV app runs its agents in /tmp/keyguard-<uid>/ (macosDevAgentSocketPath),
    // and the marker leads the bundled clients there, the browser connector included.
    // On every OS it makes `keyguard browsers` and the CLI agent use the DEV browser
    // connector registration, com.artemchep.keyguard.dev.
    if (!isReleaseFlavor.get()) from("dev-app-resources")
    into(bundledAppResourcesDir)
}

val macCertIdentity = findProperty("cert_identity") as String?

// Read lazily, so the configuration cache never stores the credentials.
val notarizationAppleId = providers.gradleProperty("notarization_apple_id")
    .orElse("stub_apple_id")
val notarizationPassword = providers.gradleProperty("notarization_password")
    .orElse("stub_password")
val notarizationAscProvider = providers.gradleProperty("notarization_asc_provider")
    .orElse("stub_asc_provider")

composeCompiler {
    stabilityConfigurationFiles.add(layout.settingsDirectory.file("config/compose/stability.conf"))
}

compose.desktop {
    application {
        mainClass = "com.artemchep.keyguard.MainKt"
        javaHome = jbrLauncher
            .map { it.metadata.installationPath.asFile.absolutePath }
            .get()
        nativeDistributions {
            // This tells Compose to bundle everything inside 'app-resources'
            // alongside your application in the final install image.
            appResourcesRootDir.set(bundledAppResourcesDir)

            macOS {
                iconFile.set(project.file("icon.icns"))
                entitlementsFile.set(project.file("default.entitlements"))
                infoPlist {
                    this.extraKeysRawXml = macExtraPlistKeys.get()
                }
            }
            windows {
                iconFile.set(project.file("icon.ico"))
                // Automatically add a shortcut to the desktop:
                // https://github.com/JetBrains/compose-multiplatform/issues/1974
                shortcut = true
                // Add a Start menu shortcut. An empty group places it directly
                // in the Programs folder; jpackage defaults to `Unknown`.
                menu = true
                menuGroup = ""

                // The UUID is used with `Windows Installer` to identify
                // products, components, upgrades, and other key elements of the installation process.
                // See:
                // https://wixtoolset.org/docs/v3/howtos/general/generate_guids/
                upgradeUuid = "846C6281-F349-4833-9E0E-AAE1C06006A0"
            }
            linux {
                iconFile.set(project.file("icon.png"))
            }

            // Try to go for native appearance as per:
            // https://stackoverflow.com/a/70902920/1408535
            jvmArgs(
                "-Dapple.awt.application.appearance=system",
            )
            // We want to explicitly include the jdk crypto module,
            // so if the JDK is missing that we are going to get an error
            // instead of silently building the app and failing in runtime.
            if (hostPlatform.isWindows) {
                jvmArgs("--add-modules=jdk.crypto.mscapi")
            }

            // Disabling core dumps
            jvmArgs(
                "-XX:-CreateCoredumpOnCrash",
                "-XX:-HeapDumpOnOutOfMemoryError",
            )
            // The AppCDS archive records the build machine's paths. The
            // installed app still uses it, but would print a warning for
            // each jar on every launch.
            jvmArgs("-Xlog:cds*=off")
            // Give unused heap back to the system. By default the heap may
            // grow to a quarter of the RAM, keeps up to 70% of itself free,
            // and shrinks only in a collection that an idle app never runs.
            jvmArgs(
                "-XX:MinHeapFreeRatio=10",
                "-XX:MaxHeapFreeRatio=30",
                // Milliseconds without a collection before one runs.
                "-XX:G1PeriodicGCInterval=300000",
            )

            includeAllModules = true
            val formats = listOfNotNull(
                TargetFormat.Dmg,
                TargetFormat.Msi,
                TargetFormat.Deb,
                // Because of this bug you can not build for macOS and
                // have the app image distribution format enabled.
                // See:
                // https://github.com/JetBrains/compose-multiplatform/issues/3814
                TargetFormat.AppImage.takeUnless { hostPlatform.isMacOs },
            ).toTypedArray()
            targetFormats(*formats)

            packageName = "Keyguard"
            packageVersion = libs.versions.appVersionName.get()

            macOS {
                bundleID = appId
                signing {
                    val certIdentity = macCertIdentity
                    if (certIdentity != null) {
                        println("Signing identity ${certIdentity.take(2)}****")
                        sign.set(true)
                        identity.set(certIdentity)
                        // The certificate should be added to the
                        // keychain by this time.
                    } else {
                        println("No signing identity!")
                    }
                }
                notarization {
                    appleID.set(notarizationAppleId)
                    teamID.set(notarizationAscProvider)
                    password.set(notarizationPassword)
                }
            }
        }

        buildTypes {
            release {
                proguard {
                    isEnabled = true
                    obfuscate = true
                    optimize = true
                    configurationFiles.from(
                        project.file("../common/proguard-rules.pro"),
                        project.file("proguard-rules.pro"),
                    )
                }
                // Archive the classes loaded at startup, so the app starts
                // faster. On Windows the JetBrains Runtime 21 loses most of
                // the gain when the app is installed elsewhere, see JBR-9098.
                if (!hostPlatform.isWindows) {
                    aot {
                        mode = AotMode.AppCdsPrebuild
                    }
                }
            }
        }
    }
}

tasks.named { it == "prepareAppResources" }.configureEach {
    dependsOn(prepareBundledAppResources)
}

// Compose sets the app image's launcher arguments after project evaluation.
afterEvaluate {
    tasks.named<AbstractJPackageTask>("createReleaseDistributableImpl") {
        // Prevent attach-based heap dumps of unlocked vaults in packaged releases.
        launcherJvmArgs.add("-XX:+DisableAttachMechanism")
        if (hostPlatform.isWindows) {
            launcherJvmArgs.add("-Dkeyguard.windows.excludeHeapFromErrorReports=true")
        }
    }
}

tasks.withType<AbstractNotarizationTask>().configureEach {
    // The deprecated ascProvider property of Compose's notarization settings
    // throws when the configuration cache serializes it.
    notCompatibleWithConfigurationCache("Compose notarization settings can not be serialized")
    // Task actions capture locals only: the configuration cache cannot store the script.
    val appleId = notarizationAppleId
    val password = notarizationPassword
    val ascProvider = notarizationAscProvider
    doFirst {
        println("Notarization Apple Id ${appleId.get().take(2)}****")
        println("Notarization Password ${password.get().take(2)}****")
        println("Notarization ASC Provider ${ascProvider.get().take(2)}****")
    }
}

// Signs a macOS app bundle again, with the hardened runtime and the app's
// entitlements, without --deep, which keeps the signatures inside it. Ad hoc
// signatures ("-") can't have a secure timestamp.
fun macAppResign(identity: String, appBundle: Provider<String>): CodesignAction =
    objects.newInstance<CodesignAction>().apply {
        arguments.addAll(
            if (identity == "-") "--timestamp=none" else "--timestamp",
            "--options", "runtime",
            "--entitlements", project.file("default.entitlements").absolutePath,
            "--sign", identity,
        )
        arguments.add(appBundle)
    }

// The Safari extension: an app extension, KeyguardSafari.appex, in
// Keyguard.app/Contents/PlugIns, see browserExtension/safari/build-appex.sh.
// jpackage's --app-content can't carry it: with signing on, jpackage re-signs
// every executable in the bundle with the app's entitlements, the appex's too.
// So it goes in after Compose has signed the app image, and the app is signed
// again around it, without --deep, which keeps the appex's own signature.
// -Pkeyguard.safariExtension=false skips it, for builds without pnpm or Xcode.
val safariExtensionEnabled = hostPlatform.isMacOs &&
    providers.gradleProperty("keyguard.safariExtension").map { it.toBoolean() }.getOrElse(true)
if (safariExtensionEnabled) {
    val browserExtensionDir = layout.settingsDirectory.dir("browserExtension")
    // A DEV app's agent listens on the DEV port, which WXT's development mode dials.
    val safariWebExtensionMode = if (isReleaseFlavor.get()) "production" else "development"
    val safariWebExtensionDir = browserExtensionDir.dir(
        if (safariWebExtensionMode == "production") ".output/safari-mv3" else ".output/safari-mv3-dev",
    )
    val buildSafariWebExtension = tasks.register<Exec>("buildSafariWebExtension") {
        description = "Builds the Safari web extension into browserExtension/.output."
        inputs.files(
            browserExtensionDir.asFileTree.matching {
                exclude("node_modules/**", ".output/**", ".wxt/**", "safari/**", "tests/**")
            },
        )
            .withPropertyName("sources")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.files(
            layout.settingsDirectory.dir("browserShared").asFileTree.matching {
                include("src/**", "scripts/**", "licenses/**", "package.json", "tsconfig.json", "buf.gen.yaml")
            },
        )
            .withPropertyName("sharedSources")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        // The workspace, the linked Wasm package and the extension version.
        inputs.files(
            layout.settingsDirectory.file("package.json"),
            layout.settingsDirectory.file("pnpm-workspace.yaml"),
            layout.settingsDirectory.file("pnpm-lock.yaml"),
            layout.settingsDirectory.dir("util/crypto/build/wasm/npm-noise"),
            layout.settingsDirectory.file("gradle/libs.versions.toml"),
        )
            .withPropertyName("externalInputs")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.property("mode", safariWebExtensionMode)
        outputs.dir(safariWebExtensionDir)
        workingDir(browserExtensionDir)
        commandLine(
            "sh",
            "-c",
            """
            if ! command -v pnpm >/dev/null 2>&1 || [ ! -d node_modules ]; then
                echo "error: the Safari extension needs pnpm and the setup of browserExtension/BUILDING.md." >&2
                echo "Build without it: -Pkeyguard.safariExtension=false" >&2
                exit 1
            fi
            exec pnpm build:safari --mode $safariWebExtensionMode
            """.trimIndent(),
        )
    }

    val safariDir = browserExtensionDir.dir("safari")
    val safariAppexDir = layout.buildDirectory.dir("safari")
    // Ad hoc without a Developer ID, like the rest of the app.
    val safariIdentity = macCertIdentity ?: "-"
    val buildSafariAppex = tasks.register<Exec>("buildSafariAppex") {
        description = "Builds and signs the Safari app extension, KeyguardSafari.appex."
        inputs.files(buildSafariWebExtension)
            .withPropertyName("webExtension")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.files(
            safariDir.asFileTree.matching { exclude("*.xcodeproj/**") },
            layout.settingsDirectory.dir("xcode").asFileTree.matching { include("*.xcconfig") },
        )
            .withPropertyName("sources")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.property("hostBundleId", appId)
        inputs.property("version", libs.versions.appVersionName)
        inputs.property("identity", safariIdentity)
        outputs.dir(safariAppexDir)
        commandLine(
            "sh",
            safariDir.file("build-appex.sh").asFile.absolutePath,
            "--host-bundle-id", appId,
            "--version", libs.versions.appVersionName.get(),
            "--web-extension", safariWebExtensionDir.asFile.absolutePath,
            safariAppexDir.get().asFile.absolutePath,
            safariIdentity,
        )
    }

    // Task actions capture locals only: the configuration cache cannot store the script.
    val appex = safariAppexDir.map { it.dir("KeyguardSafari.appex") }
    tasks.withType<AbstractJPackageTask>().configureEach {
        if (targetFormat != TargetFormat.AppImage) {
            return@configureEach
        }

        inputs.files(buildSafariAppex)
            .withPropertyName("safariAppex")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        val appBundle = destinationDir.zip(packageName) { dir, name -> dir.dir("$name.app") }
        // Before the release AppCDS training run, whose re-sign keeps the appex too.
        doLast {
            val app = appBundle.get().asFile
            val target = app.resolve("Contents/PlugIns/KeyguardSafari.appex")
            target.deleteRecursively()
            target.parentFile.mkdirs()
            // ditto keeps the bundle's symlinks and file modes.
            val ditto = ProcessBuilder("ditto", appex.get().asFile.absolutePath, target.absolutePath)
                .redirectErrorStream(true)
                .start()
            val output = ditto.inputStream.bufferedReader().readText()
            check(ditto.waitFor() == 0) {
                "Could not embed the Safari extension:\n$output"
            }
        }
        doLast(macAppResign(safariIdentity, appBundle.map { it.asFile.absolutePath }))
    }
}

// The AppCDS training run writes app.jsa into the app bundle after Compose
// has signed it, and jpackage packs a signed bundle as is. Sign it again:
// with the Developer ID, or ad hoc when the Safari extension's doLast has
// signed the bundle ad hoc.
if (hostPlatform.isMacOs && (macCertIdentity != null || safariExtensionEnabled)) {
    val resign = macAppResign(
        identity = macCertIdentity ?: "-",
        appBundle = layout.buildDirectory
            .dir("compose/binaries/main-release/app/Keyguard.app")
            .map { it.asFile.absolutePath },
    )
    tasks.named { it == "createReleaseAotArchive" }.configureEach {
        doLast(resign)
    }
}

if (!hostPlatform.isWindows) {
    // Task actions capture locals only: the configuration cache cannot store the script.
    val executableNames = executableAppResourceNames
    val appResourcesPath = if (hostPlatform.isMacOs) ".app/Contents/app/resources" else "/lib/app/resources"
    tasks.withType<AbstractJPackageTask>().configureEach {
        if (targetFormat != TargetFormat.AppImage) {
            return@configureEach
        }

        val appResourcesDirectory = destinationDir.zip(packageName) { dir, name -> dir.dir(name + appResourcesPath) }

        // Compose's app-resource copy does not preserve POSIX executable bits.
        // Repair the app image before verification or downstream packaging.
        outputs.upToDateWhen {
            executableNames.all { name ->
                appResourcesDirectory.get().asFile.resolve(name).canExecute()
            }
        }
        doLast {
            executableNames.forEach { name ->
                val executable = appResourcesDirectory.get().asFile.resolve(name)
                check(executable.isFile) {
                    "Bundled executable is missing: $executable"
                }
                check(executable.setExecutable(true, false) && executable.canExecute()) {
                    "Could not mark bundled resource as executable: $executable"
                }
            }
        }
    }
}

// The jpackage launcher of the JetBrains Runtime 21 crashes at startup once
// the user exceeds fs.pipe-user-pages-soft, see JDK-8380085. Build the fixed
// launcher from linux-launcher/ and swap it into the app image.
//
// Remove this block and linux-launcher/ once the bundled JBR has the fix:
// - backports: https://bugs.openjdk.org/browse/JDK-8380085 lists a Backport
//   issue for our JBR line (21.0.x or 25.0.x);
// - JBR: src/jdk.jpackage/linux/native/applauncher/LinuxLauncher.c at the
//   bundled jbr-release-* tag of JetBrains/JetBrainsRuntime has `readFully`;
// - or JBR is based on JDK 27 or later, which has the fix.
// Confirm by starting the stock launcher with fs.pipe-user-pages-soft=1 as a
// non-root user: it must not exit with 139.
//
// Until then, a JBR rebased onto JDK-8384468 (21u, likely 21.0.12) changes the
// launcher interface to libapplauncher.so: re-vendor the sources from that tag.
if (hostPlatform.isLinux) {
    val launcherDir = layout.projectDirectory.dir("linux-launcher")
    val jdkIncludeDir = jbrLauncher.get().metadata.installationPath.dir("include")
    val launcherFile = layout.buildDirectory.file("linux-launcher/Keyguard")
    val compileLinuxLauncher = tasks.register<Exec>("compileLinuxLauncher") {
        description = "Compiles the jpackage app launcher with the JDK-8380085 fix."
        inputs.files(launcherDir.asFileTree.matching { include("build.sh", "src/**") })
            .withPropertyName("sources")
            .withPathSensitivity(PathSensitivity.RELATIVE)
        inputs.files(jdkIncludeDir.file("jni.h"), jdkIncludeDir.file("linux/jni_md.h"))
            .withPropertyName("jniHeaders")
            .withPathSensitivity(PathSensitivity.NONE)
        outputs.file(launcherFile)
        // The compile command lives next to the GPL sources it builds.
        executable = "sh"
        args(
            launcherDir.file("build.sh").asFile,
            jdkIncludeDir.asFile,
            launcherFile.get().asFile,
        )
    }

    tasks.withType<AbstractJPackageTask>().configureEach {
        if (targetFormat != TargetFormat.AppImage) {
            return@configureEach
        }

        inputs.files(compileLinuxLauncher)
            .withPropertyName("linuxLauncher")
            .withPathSensitivity(PathSensitivity.NONE)
        val appLauncher = destinationDir.zip(packageName) { dir, name -> dir.file("$name/bin/$name") }
        // Before the release AppCDS training run, which starts this launcher.
        doLast {
            val target = appLauncher.get().asFile
            check(target.isFile) {
                "App launcher is missing: $target"
            }
            launcherFile.get().asFile.copyTo(target, overwrite = true)
            check(target.setExecutable(true, false) && target.canExecute()) {
                "Could not mark the app launcher as executable: $target"
            }
        }
    }
}

fun Tar.installPackageDistributable(
    dependency: String,
) {
    val appVersion = libs.versions.appVersionName.get()
    val executableNames = executableAppResourceNames

    from(tasks.named(dependency)) {
        // Keep the launcher and helper binaries executable inside the tarball even if
        // their source mode was normalized by an upstream packaging step.
        eachFile {
            if (
                name == "Keyguard" ||
                name == "jspawnhelper" || // https://github.com/AChep/keyguard-app/issues/640#issuecomment-4111835953
                name in executableNames
            ) {
                permissions { unix("755") }
            }
        }
    }

    // Pack additional platform-specific files. For example for
    // Linux we want to include the Flatpak files.
    if (hostPlatform.isLinux) {
        val flatpakSources = project.file("flatpak")
        from(flatpakSources) {
            include("com.artemchep.keyguard.desktop")
            into("Keyguard/share/applications")
        }
        from(flatpakSources) {
            include("com.artemchep.keyguard.metainfo.xml")
            into("Keyguard/share/metainfo")
        }
        // polkit policy of the system authentication unlock. polkitd
        // only reads the host's /usr/share, the copy here is what the
        // documented install command reads.
        from(layout.settingsDirectory.dir("desktopLibNative/src/src/biometrics/linux")) {
            include("com.artemchep.keyguard.policy")
            into("Keyguard/share/polkit-1/actions")
        }
        from(flatpakSources) {
            include("icon.svg")
            // Rename happens on the fly during the copy
            rename { "com.artemchep.keyguard.svg" }
            into("Keyguard/share/icons/hicolor/scalable/apps")
        }
    }

    archiveBaseName = "Keyguard"
    archiveClassifier = "$appVersion-${hostPlatform.tarballSuffix}"
    compression = Compression.GZIP
    archiveExtension = "tar.gz"
}

tasks.register<Tar>("packageDistributable") {
    installPackageDistributable("createDistributable")
}

tasks.register<Tar>("packageReleaseDistributable") {
    installPackageDistributable("createReleaseDistributable")
}

// MSIX packaging (Windows only). jpackage can not produce MSIX, so we pack
// the app image together with the manifest and the tile assets from the
// 'msix' directory using the Windows SDK tools. See msix/README.md.
if (hostPlatform.isWindows) {
    val appVersion = libs.versions.appVersionName.get()
    val msixArchitecture = hostPlatform.msixArchitecture

    // Only the ZIP opts in. Leave the image used by MSI and MSIX untouched.
    fun registerPortableZip(buildType: String, binariesDirName: String) {
        val image = layout.buildDirectory.dir("compose/binaries/$binariesDirName/app/Keyguard")
        tasks.register<Zip>("package${buildType}PortableZip") {
            dependsOn("create${buildType}Distributable")
            destinationDirectory.set(layout.buildDirectory.dir("compose/binaries/$binariesDirName/portable"))
            archiveFileName.set("Keyguard-$appVersion-windows-$msixArchitecture-portable.zip")
            filteringCharset = "UTF-8"
            from(image) {
                filesMatching("app/Keyguard.cfg") {
                    filter { line ->
                        if (line.trim() == "[JavaOptions]") {
                            line + System.lineSeparator() + "java-options=-Dkeyguard.distribution=portable"
                        } else {
                            line
                        }
                    }
                }
                into("Keyguard")
            }
        }
    }
    registerPortableZip("", "main")
    registerPortableZip("Release", "main-release")

    fun msixProperty(name: String): String? = (findProperty(name) as String?)
        ?.takeIf { it.isNotBlank() }

    // Replaces @NAME@ tokens in one pass and keeps unknown ones. Copy filters
    // call it, so like windowsSdkTool it must not capture the script.
    fun replaceMsixTokens(line: String, tokens: Map<String, String>): String =
        Regex("@([A-Za-z0-9_]+)@").replace(line) { match ->
            tokens[match.groupValues[1]] ?: match.value
        }

    // Task actions call windowsSdkTool, so it must not capture the script:
    // the configuration cache can not store it.
    val msixSdkBinDir = msixProperty("msix_sdk_bin_dir")

    // Finds a Windows SDK tool, preferring the highest installed SDK version.
    fun windowsSdkTool(name: String): File {
        msixSdkBinDir?.let { return File(it, name) }
        // The ARM64 SDK tools are not present in every SDK installation. The
        // x64 tools can still pack and sign ARM64 packages under emulation.
        val toolArchitectures = listOf(msixArchitecture, "x64").distinct()
        val tool = listOfNotNull(System.getenv("ProgramFiles(x86)"), System.getenv("ProgramFiles"))
            .map { File(it, "Windows Kits/10/bin") }
            .flatMap { it.listFiles()?.toList().orEmpty() }
            .filter { it.name.startsWith("10.") }
            .sortedByDescending { dir ->
                dir.name.split('.')
                    .fold(0L) { acc, part -> acc * 100000 + (part.toLongOrNull() ?: 0L) }
            }
            .asSequence()
            .flatMap { dir ->
                toolArchitectures.asSequence().map { architecture ->
                    dir.resolve("$architecture/$name")
                }
            }
            .firstOrNull { it.isFile }
        return tool
            ?: error(
                "$name was not found for $msixArchitecture. " +
                    "Install the Windows 10/11 SDK or set -Pmsix_sdk_bin_dir=<dir>.",
            )
    }

    data class MsixFlavor(
        val id: String,
        val fileName: String,
        val identityName: String?,
        val publisher: String?,
    ) {
        val isConfigured get() = identityName != null && publisher != null
    }

    val msixVersion = msixProperty("msix_version") ?: "$appVersion.0"
    val msixPublisherDisplayName = msixProperty("msix_publisher_display_name") ?: "Artem Chepurnyi"
    val msixFlavors = listOf(
        // Identity values come from the Partner Center, the Store
        // signs the package itself.
        MsixFlavor(
            id = "store",
            fileName = "Keyguard-$appVersion-$msixArchitecture-store.msix",
            identityName = msixProperty("msix_store_identity_name"),
            publisher = msixProperty("msix_store_publisher"),
        ),
        // Publisher must match the subject of the signing certificate.
        MsixFlavor(
            id = "sideload",
            fileName = "Keyguard-$appVersion-$msixArchitecture.msix",
            identityName = msixProperty("msix_sideload_identity_name") ?: "ArtemChepurnyi.Keyguard",
            publisher = msixProperty("msix_sideload_publisher") ?: "CN=Artem Chepurnyi",
        ),
    )

    // The Store needs a HeadlessAppBypass waiver for the hidden CLI application (#1692).
    val cliApplication = providers.fileContents(layout.projectDirectory.file("msix/KeyguardCli.xml.in")).asText

    fun registerMsixTasks(
        buildType: String,
        binariesDirName: String,
    ) {
        val binariesDir = layout.buildDirectory.dir("compose/binaries/$binariesDirName")
        val appImageDir = binariesDir.map { it.dir("app/Keyguard") }
        val outputDir = binariesDir.map { it.dir("msix") }

        val packageTasks = msixFlavors.map { flavor ->
            val flavorName = flavor.id.replaceFirstChar { it.uppercase() }
            val isConfigured = flavor.isConfigured
            // Stable across updates/architectures, distinct for independently installable identities.
            val passkeyClsid = UUID.nameUUIDFromBytes(
                "keyguard-passkeys:${flavor.identityName}:${flavor.publisher}".toByteArray(Charsets.UTF_8),
            ).toString()
            val stagingDir = binariesDir.map { it.dir("msix-staging/${flavor.id}") }
            // The Store updates the app itself, so the app must not link to GitHub
            // releases. AppDistribution reads this JVM option.
            val isStore = flavor.id == "store"
            val storeJavaOption = "java-options=-Dkeyguard.distribution=msix-store"
            val stagedCfg = stagingDir.map { it.file("app/Keyguard.cfg") }
            val prepareTask = tasks.register<Sync>("prepare${buildType}Msix$flavorName") {
                val manifestTokens = mapOf(
                    "IDENTITY_NAME" to flavor.identityName.orEmpty(),
                    "PUBLISHER" to flavor.publisher.orEmpty(),
                    "PUBLISHER_DISPLAY_NAME" to msixPublisherDisplayName,
                    "PROCESSOR_ARCHITECTURE" to msixArchitecture,
                    "VERSION" to msixVersion,
                    "PASSKEY_CLSID" to passkeyClsid,
                ).mapValues { (_, value) -> XmlUtil.escapeXml(value) }
                // Insert the trusted XML fragment after escaping the manifest's property values.
                val tokens = manifestTokens + ("CLI_APPLICATION" to if (isStore) "" else cliApplication.get().trimEnd())
                inputs.property("manifestTokens", tokens)
                dependsOn("create${buildType}Distributable")
                onlyIf { isConfigured }
                filteringCharset = "UTF-8"
                from(appImageDir) {
                    if (isStore) {
                        // The jpackage launcher reads the JVM options from here.
                        filesMatching("app/Keyguard.cfg") {
                            filter { line ->
                                if (line.trim() == "[JavaOptions]") {
                                    line + System.lineSeparator() + storeJavaOption
                                } else {
                                    line
                                }
                            }
                        }
                    }
                }
                from(project.file("msix/Assets")) {
                    into("Assets")
                }
                from(project.file("msix/AppxManifest.xml")) {
                    filter { line -> replaceMsixTokens(line, tokens) }
                }
                from(project.file("msix/keyguard-passkeys.json")) {
                    filter { line -> replaceMsixTokens(line, mapOf("PASSKEY_CLSID" to passkeyClsid)) }
                }
                into(stagingDir)
                if (isStore) {
                    // A change of the jpackage cfg format must not
                    // drop the option silently.
                    doLast {
                        val cfg = stagedCfg.get().asFile
                        check(cfg.isFile && cfg.readLines().any { it.trim() == storeJavaOption }) {
                            "The staged $cfg has no '$storeJavaOption' line"
                        }
                    }
                }
            }
            tasks.register<Exec>("package${buildType}Msix$flavorName") {
                group = "compose desktop"
                description = "Packs the ${flavor.id} MSIX package."
                dependsOn(prepareTask)
                onlyIf { isConfigured }
                val output = outputDir.map { it.file(flavor.fileName) }
                inputs.dir(stagingDir)
                outputs.file(output)
                doFirst {
                    val file = output.get().asFile
                    file.parentFile.mkdirs()
                    file.delete()
                    commandLine(
                        windowsSdkTool("makeappx.exe").absolutePath,
                        "pack", "/o",
                        "/d", stagingDir.get().asFile.absolutePath,
                        "/p", file.absolutePath,
                    )
                }
            }
        }

        val sideloadFileName = msixFlavors.first { it.id == "sideload" }.fileName
        val pfxPassword = providers.gradleProperty("msix_sideload_pfx_password")
        val signTask = tasks.register<Exec>("sign${buildType}Msix") {
            group = "compose desktop"
            description = "Signs the sideload MSIX package, if a certificate is configured."
            dependsOn(packageTasks)
            val pfxPath = msixProperty("msix_sideload_pfx_path")
            onlyIf {
                if (pfxPath == null) {
                    println("No MSIX signing certificate, the sideload package is left unsigned!")
                }
                pfxPath != null
            }
            doFirst {
                val args = mutableListOf(
                    windowsSdkTool("signtool.exe").absolutePath,
                    "sign",
                    "/fd", "SHA256",
                    "/td", "SHA256",
                    "/tr", "http://timestamp.digicert.com",
                    "/f", pfxPath!!,
                )
                pfxPassword.orNull
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { args += listOf("/p", it) }
                args += outputDir.get().file(sideloadFileName).asFile.absolutePath
                commandLine(args)
            }
        }

        tasks.register("package${buildType}Msix") {
            group = "compose desktop"
            description = "Packs the store and sideload MSIX packages."
            dependsOn(packageTasks)
            dependsOn(signTask)
        }
    }

    registerMsixTasks(buildType = "", binariesDirName = "main")
    registerMsixTasks(buildType = "Release", binariesDirName = "main-release")
}
