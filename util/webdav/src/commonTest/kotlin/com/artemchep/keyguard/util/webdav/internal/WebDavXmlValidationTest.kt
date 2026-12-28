package com.artemchep.keyguard.util.webdav.internal

import kotlin.test.Test
import kotlin.test.assertEquals

class WebDavXmlValidationTest {
    @Test
    fun `DAV matching retains namespace identity across prefix changes`() {
        val entries = WebDavXml.parseMultiStatus(
            """
            <multistatus xmlns="DAV:" xmlns:x="urn:foreign">
              <x:response><href>/ignored</href></x:response>
              <response><x:href>/ignored</x:href><href>/first</href></response>
              <d:response xmlns:d="DAV:"><d:href>/second</d:href></d:response>
            </multistatus>
            """.trimIndent(),
        )

        assertEquals(listOf("/first", "/second"), entries.map { it.href })
    }
}
