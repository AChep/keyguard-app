package com.artemchep.keyguard.feature.authrequest

/** The kind of device that sent a request, for its icon. */
enum class AuthRequestDeviceKind {
    CLI,
    EXTENSION,
    ANDROID,
    IOS,
    MACOS,
    WINDOWS,
    LINUX,
    BROWSER,
    OTHER,
}

private val browserNames = listOf(
    "browser",
    "chrome",
    "duckduckgo",
    "edge",
    "explorer",
    "firefox",
    "opera",
    "safari",
    "vivaldi",
)

/**
 * Returns the kind of a device type as the server names it, such as
 * `Android`, `Chrome Extension` or `macOS CLI`.
 */
internal fun authRequestDeviceKind(deviceType: String?): AuthRequestDeviceKind {
    val name = deviceType
        ?.lowercase()
        ?.replace(" ", "")
        .orEmpty()
    return when {
        // Before the operating systems: a CLI and an
        // extension name the platform they run on.
        name.endsWith("cli") -> AuthRequestDeviceKind.CLI
        "extension" in name -> AuthRequestDeviceKind.EXTENSION
        "android" in name -> AuthRequestDeviceKind.ANDROID
        name.startsWith("ios") -> AuthRequestDeviceKind.IOS
        "macos" in name -> AuthRequestDeviceKind.MACOS
        "windows" in name || name == "uwp" -> AuthRequestDeviceKind.WINDOWS
        "linux" in name -> AuthRequestDeviceKind.LINUX
        browserNames.any { it in name } -> AuthRequestDeviceKind.BROWSER
        else -> AuthRequestDeviceKind.OTHER
    }
}
