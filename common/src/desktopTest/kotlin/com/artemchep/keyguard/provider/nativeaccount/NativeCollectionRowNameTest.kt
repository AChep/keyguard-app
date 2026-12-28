package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The name of a shared collection's `collection` row while its name is not received: the first
 * eight characters of its id, so that no screen shows an empty name.
 */
class NativeCollectionRowNameTest {
    @Test
    fun `a shared collection whose name is not received is named by its short id`() {
        val shared = newTestNativeAccount(type = AccountType.Shareable)
        // Made as the host makes one, with no name.
        val collection = shared.createCollection()
        val row = shared.database.collectionQueries
            .getByCollectionId(collection.toString())
            .executeAsOne()
            .data_
        assertEquals(collection.toString().take(8), row.name)
        assertEquals(shared.token.account, row.organizationId)
        assertFalse(row.toDomain().hidden)
    }
}
