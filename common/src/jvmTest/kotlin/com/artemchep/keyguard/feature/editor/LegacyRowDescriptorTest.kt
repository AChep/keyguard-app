package com.artemchep.keyguard.feature.editor

import java.io.ObjectInputStream
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals

class LegacyRowDescriptorTest {
    // ObjectOutputStream fixtures from the original Vault and Bitwarden header row classes.
    @Test
    fun restoresLegacyRowDescriptors() {
        val vault = "rO0ABXNyAD1jb20uYXJ0ZW1jaGVwLmtleWd1YXJkLmZlYXR1cmUuaG9tZS52YXVsdC5hZGQuRm9vMlBl" +
            "cnNpc3RhYmxl6QOP4Sio/AQCAAJMAANrZXl0ABJMamF2YS9sYW5nL1N0cmluZztMAAR0eXBlcQB+AAF4" +
            "cHQAD2ZpZWxkLmluaXRpYWwuMHQABHRleHQ="
        val header = "rO0ABXNyAD1jb20uYXJ0ZW1jaGVwLmtleWd1YXJkLmZlYXR1cmUuYXV0aC5iaXR3YXJkZW4uRm9vMlBl" +
            "cnNpc3RhYmxlVmRj3a86hgoCAAJMAANrZXl0ABJMamF2YS9sYW5nL1N0cmluZztMAAR0eXBlcQB+AAF4" +
            "cHQAD2ZpZWxkLmluaXRpYWwuMHQABHRleHQ="
        for (encoded in listOf(vault, header)) {
            val row = ObjectInputStream(Base64.decode(encoded).inputStream()).use { it.readObject() }
            assertEquals(RowDescriptor("field.initial.0", "text"), row)
        }
    }
}
