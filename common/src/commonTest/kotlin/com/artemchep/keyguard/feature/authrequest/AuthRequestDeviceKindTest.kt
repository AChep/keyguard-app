package com.artemchep.keyguard.feature.authrequest

import kotlin.test.Test
import kotlin.test.assertEquals

class AuthRequestDeviceKindTest {
    @Test
    fun `a mobile device is its platform`() {
        assertEquals(AuthRequestDeviceKind.ANDROID, authRequestDeviceKind("Android"))
        assertEquals(AuthRequestDeviceKind.IOS, authRequestDeviceKind("iOS"))
    }

    @Test
    fun `a desktop app is its operating system`() {
        assertEquals(AuthRequestDeviceKind.WINDOWS, authRequestDeviceKind("Windows"))
        assertEquals(AuthRequestDeviceKind.WINDOWS, authRequestDeviceKind("UWP"))
        assertEquals(AuthRequestDeviceKind.MACOS, authRequestDeviceKind("macOS"))
        assertEquals(AuthRequestDeviceKind.LINUX, authRequestDeviceKind("Linux"))
    }

    @Test
    fun `a CLI is a CLI whatever system it runs on`() {
        assertEquals(AuthRequestDeviceKind.CLI, authRequestDeviceKind("macOS CLI"))
        assertEquals(AuthRequestDeviceKind.CLI, authRequestDeviceKind("WindowsCli"))
    }

    @Test
    fun `a browser extension is an extension and not its browser`() {
        assertEquals(AuthRequestDeviceKind.EXTENSION, authRequestDeviceKind("Chrome Extension"))
        assertEquals(AuthRequestDeviceKind.EXTENSION, authRequestDeviceKind("SafariExtension"))
    }

    @Test
    fun `a web vault is a browser`() {
        assertEquals(AuthRequestDeviceKind.BROWSER, authRequestDeviceKind("Firefox"))
        assertEquals(AuthRequestDeviceKind.BROWSER, authRequestDeviceKind("Unknown Browser"))
    }

    @Test
    fun `an unknown or missing type is other`() {
        assertEquals(AuthRequestDeviceKind.OTHER, authRequestDeviceKind("SDK"))
        assertEquals(AuthRequestDeviceKind.OTHER, authRequestDeviceKind(null))
    }
}
