import com.artemchep.keyguard.buildplugins.apple.appleDeploymentConfigContent
import com.artemchep.keyguard.buildplugins.apple.updateSwiftPackageVersions
import com.artemchep.keyguard.buildplugins.apple.updateXcodeSqlCipherVersion
import com.artemchep.keyguard.buildplugins.cargo.cargoWorkspaceVersionUpdates
import com.artemchep.keyguard.buildplugins.cargo.writeCargoWorkspaceVersionUpdates
import com.artemchep.keyguard.buildplugins.setup.InstallInitScriptTask
import com.artemchep.keyguard.buildplugins.version.requireAppVersionName
import org.gradle.buildconfiguration.tasks.UpdateDaemonJvm
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JvmVendorSpec

// This is necessary to avoid the plugins to be loaded multiple times
// in each subproject's classloader.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.baseline.profile) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.plugin.compose) apply false
    alias(libs.plugins.kotlin.plugin.parcelize) apply false
    alias(libs.plugins.kotlin.plugin.serialization) apply false
    alias(libs.plugins.compose) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.crashlytics) apply false
    alias(libs.plugins.sqldelight) apply false
    alias(libs.plugins.buildkonfig) apply false
    alias(libs.plugins.license.check) apply false
    alias(libs.plugins.versions) apply true
    alias(libs.plugins.version.catalog.update) apply true
    id("keyguard.ktlint")
    id("keyguard.crypto-dependency-policy")
}

tasks.named<UpdateDaemonJvm>("updateDaemonJvm") {
    languageVersion = JavaLanguageVersion.of(libs.versions.jdk.get().toInt())
    // We use Jetbrains distribution because it contains many fixes
    // for AWT. For example, with the other distributions I can not
    // make a POPUP window and have an input field in it.
    vendor = JvmVendorSpec.JETBRAINS
}

// Xcode reads this committed configuration before running any build scripts.
// Regenerate it when appVersionName changes; CI checks it without rewriting it.
val appleVersionConfig = layout.projectDirectory.file("xcode/Version.xcconfig")
val appleVersionConfigContent =
    libs.versions.appVersionName.map { version ->
        requireAppVersionName(version)
        "// Generated from gradle/libs.versions.toml. Do not edit.\n" +
            "// Regenerate with ./gradlew generateAppleVersion.\n" +
            "MARKETING_VERSION = $version\n"
    }

tasks.register("generateAppleVersion") {
    group = "build setup"
    description = "Updates the shared Apple marketing version from the version catalog."
    val config = appleVersionConfig
    val content = appleVersionConfigContent
    inputs.property("content", content)
    outputs.file(config)
    doLast {
        config.asFile.writeText(content.get())
    }
}

tasks.register("checkAppleVersion") {
    group = "verification"
    description = "Checks that the committed Apple marketing version matches the version catalog."
    // Order an explicitly requested generation first, but never regenerate during a check.
    mustRunAfter("generateAppleVersion")
    val config = appleVersionConfig
    val content = appleVersionConfigContent
    inputs.files(config).withPathSensitivity(PathSensitivity.NONE)
    inputs.property("content", content)
    doLast {
        check(config.asFile.isFile && config.asFile.readText() == content.get()) {
            "xcode/Version.xcconfig is missing or stale. Run ./gradlew generateAppleVersion " +
                "and commit the updated file."
        }
    }
}

// Only the root Cargo workspace reports appVersionName; the crypto workspace keeps a
// fixed version. Update the committed Cargo metadata explicitly; builds never rewrite it.
tasks.register("generateRustVersion") {
    group = "build setup"
    description = "Updates Rust workspace and lockfile versions from the version catalog."
    val rootDir = layout.projectDirectory.asFile
    val version = libs.versions.appVersionName
    doLast {
        val updates = cargoWorkspaceVersionUpdates(rootDir, version.get())
        writeCargoWorkspaceVersionUpdates(rootDir, updates)
        updates.keys.forEach { path -> logger.lifecycle("Updated $path") }
    }
}

tasks.register("checkRustVersion") {
    group = "verification"
    description = "Checks that committed Rust versions match the version catalog."
    // Order an explicitly requested generation first, but never regenerate during a check.
    mustRunAfter("generateRustVersion")
    val rootDir = layout.projectDirectory.asFile
    val version = libs.versions.appVersionName
    doLast {
        val stale = cargoWorkspaceVersionUpdates(rootDir, version.get()).keys
        check(stale.isEmpty()) {
            "${stale.joinToString()} has stale Rust versions. Run ./gradlew generateAppVersions " +
                "and commit the updated files."
        }
    }
}

val appleDeploymentConfig = layout.projectDirectory.file("xcode/DeploymentTargets.xcconfig")
val appleUiPackageManifest = layout.projectDirectory.file("appleUi/Package.swift")
val appleSqlCipherSpec = layout.projectDirectory.file("xcode/sqlcipher.yml")
val appleMacosDeploymentTarget = libs.versions.appleMacosDeploymentTarget
val appleIosDeploymentTarget = libs.versions.appleIosDeploymentTarget

tasks.register("generateAppleDeploymentTargets") {
    group = "build setup"
    description = "Updates Apple deployment targets and SQLCipher versions from the version catalog."
    val config = appleDeploymentConfig
    val packageManifest = appleUiPackageManifest
    val sqlCipherSpec = appleSqlCipherSpec
    val sqlCipherVersion = libs.versions.sqlcipherApple
    val macosVersion = appleMacosDeploymentTarget
    val iosVersion = appleIosDeploymentTarget
    inputs.property("macosDeploymentTarget", macosVersion)
    inputs.property("iosDeploymentTarget", iosVersion)
    inputs.property("sqlcipherApple", sqlCipherVersion)
    outputs.file(config)
    outputs.file(packageManifest)
    outputs.file(sqlCipherSpec)
    doLast {
        val macos = macosVersion.get()
        val ios = iosVersion.get()
        config.asFile.writeText(appleDeploymentConfigContent(macos, ios))
        val packageSource = packageManifest.asFile.readText()
        packageManifest.asFile.writeText(
            updateSwiftPackageVersions(packageSource, macos, ios, sqlCipherVersion.get()),
        )
        sqlCipherSpec.asFile.writeText(
            updateXcodeSqlCipherVersion(sqlCipherSpec.asFile.readText(), sqlCipherVersion.get()),
        )
    }
}

tasks.register("checkAppleDeploymentTargets") {
    group = "verification"
    description = "Checks Apple deployment targets and SQLCipher versions against the version catalog."
    mustRunAfter("generateAppleDeploymentTargets")
    val config = appleDeploymentConfig
    val packageManifest = appleUiPackageManifest
    val sqlCipherSpec = appleSqlCipherSpec
    val sqlCipherVersion = libs.versions.sqlcipherApple
    val macosVersion = appleMacosDeploymentTarget
    val iosVersion = appleIosDeploymentTarget
    inputs.files(config, packageManifest, sqlCipherSpec).withPathSensitivity(PathSensitivity.NONE)
    inputs.property("macosDeploymentTarget", macosVersion)
    inputs.property("iosDeploymentTarget", iosVersion)
    inputs.property("sqlcipherApple", sqlCipherVersion)
    doLast {
        val macos = macosVersion.get()
        val ios = iosVersion.get()
        val expectedConfig = appleDeploymentConfigContent(macos, ios)
        check(config.asFile.isFile && config.asFile.readText() == expectedConfig) {
            "xcode/DeploymentTargets.xcconfig is missing or stale. Run " +
                "./gradlew generateAppleConfiguration and commit the updated file."
        }
        val spec = sqlCipherSpec.asFile.readText()
        check(spec == updateXcodeSqlCipherVersion(spec, sqlCipherVersion.get())) {
            "xcode/sqlcipher.yml has a stale SQLCipher version. Run " +
                "./gradlew generateAppleConfiguration and commit the updated file."
        }
        val packageSource = packageManifest.asFile.readText()
        check(packageSource == updateSwiftPackageVersions(packageSource, macos, ios, sqlCipherVersion.get())) {
            "appleUi/Package.swift has stale versions. Run " +
                "./gradlew generateAppleConfiguration and commit the updated file."
        }
    }
}

tasks.register("generateAppleConfiguration") {
    group = "build setup"
    description = "Updates generated Apple build configuration from the version catalog."
    dependsOn("generateAppleVersion", "generateAppleDeploymentTargets")
}

tasks.register("checkAppleConfiguration") {
    group = "verification"
    description = "Checks generated Apple build configuration against the version catalog."
    dependsOn("checkAppleVersion", "checkAppleDeploymentTargets")
}

tasks.register("generateAppVersions") {
    group = "build setup"
    description = "Updates committed Apple configuration and Rust versions from the version catalog."
    dependsOn("generateAppleConfiguration", "generateRustVersion")
}

// CI runs this check; keep its inputs in the check_lint.yml path filters.
tasks.register("checkAppVersions") {
    group = "verification"
    description = "Checks committed Apple configuration and Rust versions against the version catalog."
    dependsOn("checkAppleConfiguration", "checkRustVersion")
}

// Changes the Gradle home of the person who runs it, so no other task may depend on it.
tasks.register<InstallInitScriptTask>("installBuildSlots") {
    group = "build setup"
    description = "Limits how many Keyguard builds on this machine compile :common at once."
    script = layout.projectDirectory.file("gradle/init.d/keyguard-build-slots.init.gradle.kts")
    initDirectory = gradle.gradleUserHomeDir.resolve("init.d")
    note = "Three builds may now compile :common at once. Set keyguard.buildSlots=<n> in the\n" +
        "gradle.properties next to init.d to change that. Every worktree compiles :common once more."
}
