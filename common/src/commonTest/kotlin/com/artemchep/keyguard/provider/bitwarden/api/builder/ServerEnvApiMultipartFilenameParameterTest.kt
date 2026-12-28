package com.artemchep.keyguard.provider.bitwarden.api.builder

import kotlin.test.Test
import kotlin.test.assertEquals

class ServerEnvApiMultipartFilenameParameterTest {
    @Test
    fun `filename with special characters is escaped`() {
        val expected = mapOf(
            "a\tb\nc\rd.txt" to """filename="a\tb\nc\rd.txt"""",
            "a\"b.txt" to """filename="a\"b.txt"""",
            "a\\b.txt" to """filename="a\\b.txt"""",
        )
        assertEquals(
            expected,
            expected.keys.associateWith(::multipartFilenameParameter),
        )
    }
}
