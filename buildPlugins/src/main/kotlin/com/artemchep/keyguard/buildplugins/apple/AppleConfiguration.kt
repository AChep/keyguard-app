package com.artemchep.keyguard.buildplugins.apple

/** The xcconfig with the Apple deployment targets from the version catalog. */
fun appleDeploymentConfigContent(
    macosVersion: String,
    iosVersion: String,
): String {
    val macos = validateAppleDeploymentTarget("appleMacosDeploymentTarget", macosVersion)
    val ios = validateAppleDeploymentTarget("appleIosDeploymentTarget", iosVersion)
    return "// Generated from gradle/libs.versions.toml. Do not edit.\n" +
        "// Regenerate with ./gradlew generateAppleConfiguration.\n" +
        "MACOSX_DEPLOYMENT_TARGET = $macos\n" +
        "IPHONEOS_DEPLOYMENT_TARGET = $ios\n"
}

/** Keep the checked-in SwiftPM manifest usable before Gradle runs. */
fun updateSwiftPackageVersions(
    source: String,
    macosVersion: String,
    iosVersion: String,
    sqlCipherVersion: String,
): String {
    val file = "appleUi/Package.swift"
    return source
        .replaceVersion(
            file,
            Regex("""\.macOS\("([^"]+)"\)"""),
            validateAppleDeploymentTarget("appleMacosDeploymentTarget", macosVersion),
        ).replaceVersion(
            file,
            Regex("""\.iOS\("([^"]+)"\)"""),
            validateAppleDeploymentTarget("appleIosDeploymentTarget", iosVersion),
        ).replaceVersion(
            file,
            Regex("""SQLCipher\.swift\.git", exact: "([^"]+)"\)"""),
            validateSqlCipherVersion(sqlCipherVersion),
        )
}

fun updateXcodeSqlCipherVersion(
    source: String,
    sqlCipherVersion: String,
): String =
    source.replaceVersion(
        "xcode/sqlcipher.yml",
        Regex("""(?m)^    exactVersion: (\S+)$"""),
        validateSqlCipherVersion(sqlCipherVersion),
    )

private fun String.replaceVersion(
    file: String,
    pattern: Regex,
    version: String,
): String {
    val match = pattern.findAll(this).singleOrNull()
    checkNotNull(match) { "Expected exactly one declaration matching $pattern in $file." }
    return replaceRange(checkNotNull(match.groups[1]).range, version)
}

private fun validateSqlCipherVersion(version: String): String {
    require(version.matches(Regex("""[0-9]+\.[0-9]+\.[0-9]+"""))) {
        "sqlcipherApple must use major.minor.patch, got '$version'."
    }
    return version
}

private fun validateAppleDeploymentTarget(
    name: String,
    version: String,
): String {
    require(version.matches(Regex("[0-9]+\\.[0-9]+"))) {
        "Apple deployment targets must use major.minor; $name is '$version'."
    }
    return version
}
