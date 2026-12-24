package com.artemchep.keyguard.buildplugins.apple

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AppleConfigurationTest {
    private val manifest =
        """
        platforms: [.macOS("14.0"), .iOS("18.5")],
        .package(url: "https://github.com/example/other", exact: "1.0.0"),
        .package(url: "https://github.com/sqlcipher/SQLCipher.swift.git", exact: "4.0.0"),
        """.trimIndent()

    @Test
    fun `updates the same SQLCipher pin in both manifests without changing other packages`() {
        val updated = updateSwiftPackageVersions(manifest, "14.0", "18.5", "4.1.0")
        assertEquals(manifest.replace("4.0.0", "4.1.0"), updated)
        assertEquals(updated, updateSwiftPackageVersions(updated, "14.0", "18.5", "4.1.0"))
        assertEquals(
            "    exactVersion: 4.1.0\n",
            updateXcodeSqlCipherVersion("    exactVersion: 4.0.0\n", "4.1.0"),
        )
    }

    @Test
    fun `rejects missing or ambiguous pins`() {
        assertThrows(IllegalStateException::class.java) {
            updateSwiftPackageVersions(manifest.substringBefore("SQLCipher"), "14.0", "18.5", "4.1.0")
        }
        assertThrows(IllegalStateException::class.java) {
            updateXcodeSqlCipherVersion("    exactVersion: 4.0.0\n".repeat(2), "4.1.0")
        }
    }
}
