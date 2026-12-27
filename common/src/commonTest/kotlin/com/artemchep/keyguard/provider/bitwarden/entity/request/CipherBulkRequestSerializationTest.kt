package com.artemchep.keyguard.provider.bitwarden.entity.request

import com.artemchep.keyguard.provider.bitwarden.entity.CipherRepromptTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherTypeEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CipherBulkRequestSerializationTest {
    @Test
    fun `cipher move request uses ids and folder id keys`() {
        val json = encodeToJsonObject(
            CipherMoveRequest(
                ids = listOf("cipher-1"),
                folderId = "folder-1",
            ),
        )

        assertEquals(setOf("ids", "folderId"), json.keys)
        assertEquals("cipher-1", json["ids"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("folder-1", json["folderId"]!!.jsonPrimitive.content)
    }

    @Test
    fun `cipher request leaves out a null id`() {
        val json = encodeToJsonObject(createCipherRequest().copy(id = null))

        assertTrue("id" !in json.keys)
    }

    private inline fun <reified T> encodeToJsonObject(value: T) = Json
        .parseToJsonElement(Json.encodeToString(value))
        .jsonObject

    private fun createCipherRequest() = CipherRequest(
        id = "cipher-share",
        key = null,
        type = CipherTypeEntity.SecureNote,
        organizationId = "org-1",
        folderId = null,
        name = "Cipher",
        notes = null,
        favorite = false,
        login = null,
        secureNote = null,
        card = null,
        identity = null,
        sshKey = null,
        fields = null,
        passwordHistory = null,
        attachments = null,
        attachments2 = null,
        lastKnownRevisionDate = null,
        archivedDate = null,
        reprompt = CipherRepromptTypeEntity.None,
    )
}
