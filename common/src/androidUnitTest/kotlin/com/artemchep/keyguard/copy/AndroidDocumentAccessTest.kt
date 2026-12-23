package com.artemchep.keyguard.copy

import com.artemchep.keyguard.common.service.file.DocumentAccessException
import java.io.FileNotFoundException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame

class AndroidDocumentAccessTest {
    @Test
    fun `offline cloud documents remain retryable while local missing children need access`() {
        val offline = FileNotFoundException()
        val local = "com.android.externalstorage.documents"
        assertSame(offline, documentOpenFailure("uri", "cloud", false, offline))
        val missing = documentOpenFailure("uri", local, true, IllegalArgumentException())
        assertEquals(true, assertIs<DocumentAccessException>(missing).missing)
        val denied = documentOpenFailure("uri", "cloud", false, SecurityException())
        assertEquals(false, assertIs<DocumentAccessException>(denied).missing)
        val invalid = IllegalArgumentException()
        assertSame(invalid, documentOpenFailure("uri", local, false, invalid))
    }

    @Test
    fun `only the direct parent can be granted`() {
        assertEquals("primary:Sync/Vaults", selectableParentId("primary:Sync/Vaults/db.kdbx", 36))
        assertEquals("1234:Download/Sync", selectableParentId("1234:Download/Sync/db.kdbx", 36))
        assertNull(selectableParentId("opaque", 36))
        assertNull(selectableParentId("primary:db.kdbx", 36))
    }

    @Test
    fun `restricted Android directories are excluded`() {
        assertEquals("primary:Download", selectableParentId("primary:Download/db.kdbx", 29))
        assertNull(selectableParentId("primary:Download/db.kdbx", 30))
        assertNull(selectableParentId("primary:Android/data/pkg/db.kdbx", 36))
        assertNull(selectableParentId("primary:Android/obb/db.kdbx", 36))
    }
}
