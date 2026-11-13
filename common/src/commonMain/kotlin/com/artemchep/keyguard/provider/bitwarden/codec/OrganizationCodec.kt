package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOrganization
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenKeyring
import com.artemchep.keyguard.provider.bitwarden.entity.OrganizationEntity
import kotlin.time.Clock

fun BitwardenOrganization.Companion.encrypted(
    accountId: String,
    entity: OrganizationEntity,
) = kotlin.run {
    val organizationRevision = Clock.System.now()
    val service = BitwardenService(
        remote = BitwardenService.Remote(
            id = entity.id,
            revisionDate = organizationRevision,
            deletedDate = null, // can not be trashed
        ),
        deleted = false,
        version = BitwardenService.VERSION,
    )
    BitwardenOrganization(
        accountId = accountId,
        organizationId = entity.id,
        revisionDate = organizationRevision,
        // service fields
        service = service,
        // common
        name = entity.name,
        avatarColor = entity.avatarColor,
        selfHost = entity.selfHost,
        keyBase64 = entity.key,
    )
}

/**
 * Decodes an organization of the server. Its key is the one that the
 * [keyring] unwrapped from it.
 */
fun BitwardenOrganization.Companion.decode(
    accountId: String,
    entity: OrganizationEntity,
    keyring: BitwardenKeyring,
    base64Service: Base64Service,
): BitwardenOrganization = encrypted(
    accountId = accountId,
    entity = entity,
).copy(
    keyBase64 = base64Service.encodeToString(keyring.keyFor(entity.id).encoded),
)
