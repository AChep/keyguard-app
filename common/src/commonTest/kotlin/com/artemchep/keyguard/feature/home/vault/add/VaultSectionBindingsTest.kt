package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.editor.RepeatableRows
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.tags.tagsField
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VaultSectionBindingsTest {
    private val owner = MutableStateFlow(VaultOwnershipData("one", FolderInfo.None, null, emptySet()))
    private val link = DSecret.Link("2ee4827f-0a25-4e07-a4b1-ee69c5fc7d2e")

    private fun <T> rows(capture: () -> List<T>?) = RepeatableRows<EditorItem, T>(
        flowOf(emptyList()),
        flowOf(true),
        capture,
    )

    private fun bindings(
        section: VaultTypeSection,
        tags: () -> List<String> = { emptyList() },
    ) = VaultSectionBindings(
        section = section,
        owner = owner,
        tags = tags,
        fields = { emptyList() },
        links = { listOf(link, link, DSecret.Link("invalid")) },
        attachments = { emptyList() },
    )

    @Test
    fun rebuiltTagRowStartsWithTheRetainedDraft() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        scope.textFieldHandle("tag.draft").onChange("pending")
        val tags = scope.vaultTags(listOf("saved"), MutableStateFlow(emptyMap()))
        val model = tags.items.filterIsInstance<EditorItem.Tags>().single().state.value
        assertEquals(listOf("saved"), model.tags)
        assertEquals("pending", model.draft.text)
        assertEquals(0, model.draft.textRevision)
        assertNotNull(model.draft.onChange)("edited")
        assertEquals(listOf("saved", "edited"), tags.capture())
    }

    @Test
    fun immediateSaveUsesLatestUriOwnershipAndUncommittedTag() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val factory = UriRowFactory(
            ConfirmationRouteFactoryDefault,
            object : GetAutofillDefaultMatchDetection {
                override fun invoke() = flowOf(DSecret.Uri.MatchType.Domain)
            },
            object : CipherUnsecureUrlCheck {
                override fun invoke(url: String) = false
            },
        )
        val uri = DSecret.Uri(
            "https://old.example.com",
            signatures = listOf(DSecret.Uri.Signature("old")),
            elementId = ElementId("uri-id"),
        )
        val row = with(factory) { scope.bind("uri", uri) }
        val catalog = mapOf("Project" to 1)
        val tags = scope.tagsField("tag", listOf("existing"), flowOf(catalog))
        val section = VaultTypeSection.Login(emptyList(), rows { listOfNotNull(row.read()) }, rows { emptyList() })
        val form = bindings(section) { tags.capture(catalog) }
        val before = assertNotNull(form.capture())
        assertNotNull(tags.models.first().draft.onChange)("project")
        assertNotNull(row.item.state.value.text.onChange)("https://new.example.com")
        owner.value = owner.value.copy(accountId = "two")
        val after = assertNotNull(form.capture())
        assertEquals("one", before.ownership2?.accountId)
        assertEquals(uri, before.uris.single())
        assertEquals("two", after.ownership2?.accountId)
        assertEquals(listOf("existing", "Project"), after.tags)
        assertEquals(listOf(link), after.links)
        assertEquals("uri-id", after.uris.single().elementId.value)
        assertEquals(uri.copy(uri = "https://new.example.com", signatures = emptyList()), after.uris.single())
    }

    @Test
    fun onlyTheActiveSectionCanBlockOrContributeToSave() {
        val login = VaultTypeSection.Login(emptyList(), rows { null }, rows { emptyList() })
        assertNull(bindings(login).capture())
        var current: CreateRequest.GpgKey? = null
        val form = bindings(VaultTypeSection.Gpg(emptyList(), { current }, flowOf(true)))
        assertNull(form.capture())
        val key = CreateRequest.GpgKey(fingerprint = "fingerprint")
        current = key
        val gpg = assertNotNull(form.capture())
        assertEquals(key, gpg.gpgKey)
        assertEquals(CreateRequest.SshKey(), gpg.sshKey)
        val sshSection = VaultTypeSection.Ssh(
            emptyList(),
            key = { CreateRequest.SshKey(publicKey = "key", certificate = "certificate") },
            bookmarks = rows { listOf(DSecret.SshKey.Bookmark("server", "ssh://example.com")) },
        )
        val ssh = assertNotNull(bindings(sshSection).capture())
        assertEquals("key", ssh.sshKey.publicKey)
        assertEquals("certificate", ssh.sshKey.certificate)
        assertEquals("ssh://example.com", ssh.sshKey.bookmarks.single().url)
        assertEquals(CreateRequest.GpgKey(), ssh.gpgKey)
    }
}
