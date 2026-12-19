package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.presentation.editor.EditorChange
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class VaultRowIdentityTest {
    private val credential = DSecret.Login.Fido2Credentials(
        credentialId = "credential", keyType = "public-key", keyAlgorithm = "ECDSA", keyCurve = "P-256",
        keyValue = "test", rpId = "example.com", rpName = null, counter = 0, userHandle = null,
        userName = null, userDisplayName = null, discoverable = true, creationDate = Instant.fromEpochSeconds(1),
        elementId = ElementId("passkey-id"),
    )

    @Test
    fun firstRequestContainsThePasskeyAndAllKindsOfCustomFieldsWithoutWaitingForARender() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val text = DSecret.Field("label", "text", type = DSecret.Field.Type.Hidden, elementId = ElementId("text-id"))
        val flag = DSecret.Field("flag", "true", type = DSecret.Field.Type.Boolean, elementId = ElementId("flag-id"))
        val linked = DSecret.Field(
            "linked",
            type = DSecret.Field.Type.Linked,
            elementId = ElementId("linked-id"),
            linkedId = DSecret.Field.LinkedId.entries.first { it.type == DSecret.Type.Login },
        )
        val passkey = with(PasskeyRowFactory()) { scope.bind("passkey", credential) }
        val fields = listOf(
            with(TextCustomFieldRowFactory()) { scope.bind("text", text) },
            with(BooleanCustomFieldRowFactory()) { scope.bind("flag", flag) },
            with(LinkedCustomFieldRowFactory(DSecret.Type.Login)) { scope.bind("linked", linked) },
        ).map { requireNotNull(it.read()) }
        assertEquals(listOf(text, flag, linked), fields)
        assertEquals(listOf("text-id", "flag-id", "linked-id"), fields.map { it.elementId.value })
        assertEquals(credential, passkey.read())
        assertEquals("passkey-id", passkey.read()?.elementId?.value)
    }

    @Test
    fun incomingIdentifiersDescribeUriMembersAndNeverUseCredentialMaterial() {
        val uri = DSecret.Uri("https://example.com", elementId = ElementId("uri-id"))
        val original = createSecret("id").copy(
            uris = listOf(uri),
            login = DSecret.Login(fido2Credentials = listOf(credential)),
        )
        val changed = original.copy(
            uris = listOf(uri.copy(match = DSecret.Uri.MatchType.Host)),
            login = DSecret.Login(fido2Credentials = listOf(credential.copy(counter = 1))),
        )
        assertEquals(
            listOf(
                EditorChange("uri", member = "match_detection", elementId = "uri-id"),
                EditorChange("passkey", elementId = "passkey-id"),
            ),
            original.detailChanges(changed),
        )
    }
}
