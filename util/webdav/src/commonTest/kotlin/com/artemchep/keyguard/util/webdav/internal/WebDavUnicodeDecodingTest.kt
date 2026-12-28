package com.artemchep.keyguard.util.webdav.internal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WebDavUnicodeDecodingTest {
    @Test
    fun `href path keeps a literal surrogate pair together`() {
        val baseUrl = normalizeBaseCollectionUrl(BASE_URL)
        val expected = "folder/$GRINNING_FACE.kdbx"

        assertEquals(expected, hrefToWebDavPath(baseUrl, "/dav/root/folder/$GRINNING_FACE.kdbx"))
        assertEquals(expected, hrefToWebDavPath(baseUrl, "/dav/root/folder/%F0%9F%98%80.kdbx"))
        assertEquals(expected, hrefToWebDavPath(baseUrl, "$BASE_URL/folder/$GRINNING_FACE.kdbx"))
    }

    @Test
    fun `href path tolerates a lone surrogate`() {
        val baseUrl = normalizeBaseCollectionUrl(BASE_URL)

        val path = assertNotNull(hrefToWebDavPath(baseUrl, "/dav/root/\uD83D.kdbx"))

        assertTrue(path.endsWith(".kdbx"), path)
    }

    private companion object {
        private const val BASE_URL = "https://example.com/dav/root"
        private const val GRINNING_FACE = "😀"
    }
}
