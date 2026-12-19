package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.cipherlink.canonicalizeCipherLinkIds
import com.artemchep.keyguard.feature.home.vault.add.attachment.SkeletonAttachment
import com.artemchep.keyguard.feature.home.vault.add.attachment.toRequest
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Clock

/** Page-local controls. Capture them before the asynchronous write can outlive this page. */
internal class VaultSectionBindings(
    private val section: VaultTypeSection,
    private val owner: StateFlow<VaultOwnershipData>,
    private val tags: () -> List<String>,
    private val fields: () -> List<DSecret.Field>?,
    private val links: () -> List<DSecret.Link>?,
    private val attachments: () -> List<SkeletonAttachment>?,
) {
    fun capture(): CreateRequest? {
        val linkIds = links()?.map(DSecret.Link::remoteCipherId)
        val custom = fields()
        val files = attachments()
        if (linkIds == null || custom == null || files == null) return null
        val request = CreateRequest(
            type = section.type,
            now = Clock.System.now(),
            ownership2 = owner.value.toRequest(),
            tags = tags().toPersistentList(),
            fields = custom.toPersistentList(),
            links = canonicalizeCipherLinkIds(linkIds).map(DSecret::Link).toPersistentList(),
            attachments = files.map { it.toRequest() }.toPersistentList(),
        )
        return when (section) {
            is VaultTypeSection.Login -> section.captureLogin(request)

            is VaultTypeSection.Ssh -> section.bookmarks.capture()?.let {
                request.copy(sshKey = section.key().copy(bookmarks = it.toPersistentList()))
            }

            is VaultTypeSection.Gpg -> section.key()?.let { request.copy(gpgKey = it) }

            is VaultTypeSection.Simple -> request
        }
    }

    private fun VaultTypeSection.Login.captureLogin(request: CreateRequest): CreateRequest? {
        val uris = uris.capture()
        val credentials = passkeys.capture()
        if (uris == null || credentials == null) return null
        return request.copy(
            uris = uris.toPersistentList(),
            fido2Credentials = credentials.toPersistentList(),
        )
    }
}
