package com.artemchep.keyguard.feature.p2psync.model

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The names of the kinds and scopes travel between builds and stay in storage: a rename
 * breaks both. Adding one adds it here.
 */
class SyncKindsTest {
    @Test
    fun `the wire names of the kinds never change`() {
        assertEquals(
            mapOf(
                EntryKind.EMAIL_FORWARDER to "emailForwarder",
                EntryKind.WORDLIST to "wordlist",
                EntryKind.URL_OVERRIDE to "urlOverride",
                EntryKind.URL_BLOCK to "urlBlock",
                EntryKind.PRIVILEGED_APP to "privilegedApp",
                EntryKind.WATCHTOWER_READ to "watchtowerRead",
                EntryKind.OBJECT_KEY to "objectKey",
            ),
            EntryKind.entries.associateWith { it.wireName },
        )
    }

    @Test
    fun `the wire names of the scopes never change`() {
        assertEquals(
            mapOf(SyncScope.APP to "app"),
            SyncScope.entries.associateWith { it.wireName },
        )
    }

    @Test
    fun `the room labels and SAS infos of the scopes never change`() {
        assertEquals("keyguard-app-room", SyncScope.APP.roomLabel)
        assertEquals("keyguard-sas/app/v1", SyncScope.APP.sasInfo)
        assertEquals(SyncScope.entries.size, SyncScope.entries.map { it.roomLabel }.toSet().size)
        assertEquals(SyncScope.entries.size, SyncScope.entries.map { it.sasInfo }.toSet().size)
    }
}
