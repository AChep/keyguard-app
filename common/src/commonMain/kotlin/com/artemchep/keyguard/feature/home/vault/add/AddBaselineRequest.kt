package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.cipherlink.canonicalizeCipherLinkIds
import com.artemchep.keyguard.common.service.gpgagent.isCanonical
import com.artemchep.keyguard.feature.environments.EnvironmentPayload
import com.artemchep.keyguard.feature.tags.addTags
import com.artemchep.keyguard.platform.leParseUri
import kotlinx.collections.immutable.toPersistentList
import kotlin.time.Instant

/**
 * What the editor would save for the untouched stored item. Use the same scalar
 * fields as the live editor, without any recovered draft or autofill suggestions.
 * Native saves sign only the differences from this request.
 */
internal fun DSecret.toBaselineRequest(now: Instant): CreateRequest {
    val input = editorInput(this)
    val sections = CreateRequest(
        // AddCipher has already resolved the ownership when it compares the two rows.
        ownership = CreateRequest.Ownership(
            accountId = accountId,
            folderId = folderId,
            organizationId = organizationId,
            collectionIds = collectionIds,
        ),
        type = type,
        links = canonicalizeCipherLinkIds(links.map(DSecret.Link::remoteCipherId))
            .map(DSecret::Link)
            .toPersistentList(),
        fields = fields
            .mapNotNull { field -> field.toBaselineField(type) }
            .toPersistentList(),
        tags = addTags(
            current = emptyList(),
            input = tags,
            catalog = emptyMap(),
        ).toPersistentList(),
        attachments = attachments
            .mapNotNull { attachment -> attachment.toBaselineAttachment() }
            .toPersistentList(),
        now = now,
    ).withBaselineOfType(this)
    return input.request(sections, version = null, storedIcon = input.icon)
}

/** [this] with the members of the item's type, which only the form of that type holds. */
private fun CreateRequest.withBaselineOfType(secret: DSecret): CreateRequest = when (secret.type) {
    DSecret.Type.Login -> {
        val login = secret.login
        copy(
            uris = secret.uris
                .map { uri ->
                    createUriWithPreservedSignatures(
                        uri = uri.uri,
                        match = uri.match,
                        initial = uri,
                    )
                }
                .toPersistentList(),
            fido2Credentials = login?.fido2Credentials.orEmpty().toPersistentList(),
        )
    }

    DSecret.Type.SshKey -> copy(sshKey = (secret.sshKey ?: DSecret.SshKey()).toBaselineSshKey())

    // `produceGpgKeyState`: an item without a key opens an empty one.
    DSecret.Type.GpgKey -> copy(
        gpgKey = CreateRequest.GpgKey(
            privateKeyArmored = secret.gpgKey?.privateKeyArmored.orEmpty(),
            publicKeyArmored = secret.gpgKey?.publicKeyArmored.orEmpty(),
            fingerprint = secret.gpgKey?.fingerprint.orEmpty(),
            metadata = secret.gpgKey?.metadata?.takeIf { it.isCanonical },
        ),
    )

    // The environment editor's request, `createEnvironmentRequest`.
    DSecret.Type.Environment -> copy(environment = secret.environment as? EnvironmentPayload.Decoded)

    DSecret.Type.BankAccount,
    DSecret.Type.DriversLicense,
    DSecret.Type.Passport,
    DSecret.Type.Card,
    DSecret.Type.Identity,
    DSecret.Type.SecureNote,
    DSecret.Type.None,
    -> this
}

/** A field as its factory folds it; null where the form drops it. */
private fun DSecret.Field.toBaselineField(type: DSecret.Type): DSecret.Field? = when (this.type) {
    DSecret.Field.Type.Text,
    DSecret.Field.Type.Hidden,
    -> DSecret.Field(
        name = name.orEmpty(),
        value = value.orEmpty(),
        type = this.type,
        elementId = elementId,
    )

    DSecret.Field.Type.Boolean -> DSecret.Field(
        name = name.orEmpty(),
        value = value.toBoolean().toString(),
        type = DSecret.Field.Type.Boolean,
        elementId = elementId,
    )

    // replaced by the first of this type, and a field with none is dropped.
    DSecret.Field.Type.Linked -> (
        linkedId?.takeIf { it.type == type }
            ?: DSecret.Field.LinkedId.entries.firstOrNull { it.type == type }
        )
        ?.let { linkedId ->
            DSecret.Field(
                name = name.orEmpty(),
                linkedId = linkedId,
                type = DSecret.Field.Type.Linked,
                elementId = elementId,
            )
        }
}

/** An attachment as the form folds it; null for a local one whose address it cannot read. */
private fun DSecret.Attachment.toBaselineAttachment(): CreateRequest.Attachment? = when (this) {
    is DSecret.Attachment.Remote -> CreateRequest.Attachment.Remote(
        id = id,
        name = fileName,
    )

    is DSecret.Attachment.Local -> kotlin.runCatching { leParseUri(url) }
        .getOrNull()
        ?.let { uri ->
            CreateRequest.Attachment.Local(
                id = id,
                uri = uri,
                name = fileName,
                size = size,
                keyBase64 = keyBase64,
            )
        }
}

/** Apply the same normalization as the SSH bookmark rows. */
private fun DSecret.SshKey.toBaselineSshKey() = CreateRequest.SshKey(
    privateKey = privateKey.orEmpty(),
    publicKey = publicKey.orEmpty(),
    fingerprint = fingerprint.orEmpty(),
    certificate = certificate
        ?.trim()
        ?.takeIf { it.isNotEmpty() },
    bookmarks = bookmarks
        .mapNotNull { bookmark ->
            createSshBookmark(
                text = bookmark.url,
                initial = bookmark,
            )
        }
        .toPersistentList(),
)
