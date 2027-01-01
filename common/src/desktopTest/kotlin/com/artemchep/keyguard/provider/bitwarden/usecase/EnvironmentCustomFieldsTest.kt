package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.environment.EnvironmentFixture
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher.Field
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherFixture.Companion.request
import com.artemchep.keyguard.test.environmentPayload
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EnvironmentCustomFieldsTest {
    private val environment = request().copy(
        type = DSecret.Type.Environment,
        environment = environmentPayload(EnvironmentDefinition()),
    )

    @Test
    fun `renaming an environment preserves custom fields the editor cannot represent`() = runTest {
        val fields = listOf(
            Field(name = "text", type = Field.Type.Text),
            Field(name = "hidden", type = Field.Type.Hidden),
            Field(value = "unnamed", type = Field.Type.Text),
            Field(name = "flag", value = "True", type = Field.Type.Boolean),
            Field(name = "link", type = Field.Type.Linked),
            Field(name = "extra", value = "value", type = Field.Type.Text),
        ).mapIndexed { index, field -> field.copy(elementId = ElementId("field-$index")) }
        AddCipherFixture().use { vault ->
            vault.create(environment)
            vault.insert(vault.rows().single().data_.copy(fields = fields))
            val row = vault.rows().single()
            val editor = EnvironmentFixture(backgroundScope)
            editor.ciphers.value = listOf(row.data_.toDomain(UploadTestPasswordStrength, row.dataRevCounter))
            editor.ready()
            editor.repository.rename(row.cipherId, "Renamed")
            vault.save(mapOf(row.cipherId to editor.saved.single()))

            val saved = vault.rows().single().data_
            assertEquals("Renamed", saved.name)
            assertEquals(fields, saved.fields)
            // ElementId deliberately ignores the id in equality.
            assertEquals(fields.map { it.elementId.value }, saved.fields.map { it.elementId.value })
        }
    }

    @Test
    fun `new environments validate and store their supplied fields`() = runTest {
        val field = DSecret.Field(name = "extra", type = DSecret.Field.Type.Text)
        AddCipherFixture().use { vault ->
            assertFailsWith<IllegalArgumentException> {
                vault.create(environment.copy(fields = persistentListOf(field)))
            }
            assertTrue(vault.rows().isEmpty())
            val valid = field.copy(value = "value")
            vault.create(environment.copy(fields = persistentListOf(valid)))
            assertEquals(valid, vault.rows().single().data_.fields.single().toDomain())
        }
    }

    @Test
    fun `regular item edits still validate custom fields`() = runTest {
        AddCipherFixture().use { vault ->
            val id = vault.create(request()).single()
            val invalid = DSecret.Field(name = "flag", value = "True", type = DSecret.Field.Type.Boolean)
            assertFailsWith<IllegalArgumentException> {
                vault.save(mapOf(id to request().copy(fields = persistentListOf(invalid))))
            }
        }
    }
}
