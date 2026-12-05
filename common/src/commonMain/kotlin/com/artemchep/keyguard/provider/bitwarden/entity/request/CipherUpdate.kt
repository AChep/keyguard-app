package com.artemchep.keyguard.provider.bitwarden.entity.request

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher

sealed interface CipherUpdate {
    companion object;

    val source: BitwardenCipher

    data class Modify(
        override val source: BitwardenCipher,
        val cipherId: String,
        val cipherRequest: CipherRequest,
    ) : CipherUpdate

    data class Create(
        override val source: BitwardenCipher,
        val cipherRequest: CipherRequest,
    ) : CipherUpdate

    data class CreateInOrg(
        override val source: BitwardenCipher,
        val cipherRequest: CipherCreateRequest,
    ) : CipherUpdate
}

/**
 * How the [request] for the encrypted [model] reaches the server: as an
 * update of the remote item, or else as a new item of the user or of
 * an organization.
 */
fun CipherUpdate.Companion.of(
    model: BitwardenCipher,
    request: CipherRequest,
): CipherUpdate = when {
    model.service.remote != null -> CipherUpdate.Modify(
        source = model,
        cipherId = model.service.remote.id,
        cipherRequest = request,
    )
    // Remote ID does not exist, therefore the items has not yet
    // been created on remote.
    model.organizationId != null -> CipherUpdate.CreateInOrg(
        source = model,
        cipherRequest = CipherCreateRequest(
            cipher = request,
            collectionIds = model.collectionIds,
        ),
    )

    else -> CipherUpdate.Create(
        source = model,
        cipherRequest = request,
    )
}
