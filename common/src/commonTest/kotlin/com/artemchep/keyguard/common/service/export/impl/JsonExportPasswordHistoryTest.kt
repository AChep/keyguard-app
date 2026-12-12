package com.artemchep.keyguard.common.service.export.impl

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.export.entity.ItemLoginPasswordHistoryExportEntity
import com.artemchep.keyguard.common.service.export.model.JsonExportTarget
import com.artemchep.keyguard.test.createSecret
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class JsonExportPasswordHistoryTest {
    private val history = listOf(
        entry("undated", null),
        entry("oldest", 1),
        entry("newest", 5),
        entry("first tie", 3),
        entry("older", 2),
        entry("second tie", 3),
        entry("newer", 4),
    )

    @Test
    fun `Bitwarden gets the full history newest first with stable ties and undated entries last`() {
        assertEquals(
            listOf(
                entry("newest", 5),
                entry("newer", 4),
                entry("first tie", 3),
                entry("second tie", 3),
                entry("older", 2),
                entry("oldest", 1),
                entry("undated", null),
            ),
            exportedHistory(JsonExportTarget.Bitwarden),
        )
    }

    @Test
    fun `Keyguard preserves the original history order`() {
        assertEquals(history, exportedHistory(JsonExportTarget.Keyguard))
    }

    private fun entry(password: String, seconds: Long?) = DSecret.Login.PasswordHistory(
        password = password,
        lastUsedDate = seconds?.let { Instant.fromEpochSeconds(it) },
    )

    private fun exportedHistory(target: JsonExportTarget): List<DSecret.Login.PasswordHistory> {
        val exported = JsonExportServiceImpl(Json).export(
            organizations = emptyList(),
            collections = emptyList(),
            folders = emptyList(),
            ciphers = listOf(createSecret(id = "cipher", passwordHistory = history)),
            target = target,
        )
        val item = Json.parseToJsonElement(exported).jsonObject.getValue("items").jsonArray.single().jsonObject
        return Json.decodeFromJsonElement<List<ItemLoginPasswordHistoryExportEntity>>(item.getValue("passwordHistory"))
            .map { DSecret.Login.PasswordHistory(password = it.password, lastUsedDate = it.lastUsedDate) }
    }
}
