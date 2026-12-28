package com.artemchep.keyguard.provider.bitwarden.mapper

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class CollectionMappingTest {
    private fun row(organizationId: String?) = BitwardenCollection(
        accountId = "account",
        collectionId = "collection",
        externalId = null,
        organizationId = organizationId,
        revisionDate = Instant.fromEpochSeconds(0),
        service = BitwardenService(),
        name = "",
        hidePasswords = false,
        readOnly = true,
    )

    @Test
    fun `a collection without an organization is hidden and keeps its permissions`() {
        val collection = row(organizationId = null).toDomain()
        assertTrue(collection.hidden)
        assertTrue(collection.readOnly)
    }

    @Test
    fun `a collection of an organization shows`() {
        val collection = row(organizationId = "organization").toDomain()
        assertFalse(collection.hidden)
        assertEquals("organization", collection.organizationId)
    }
}
