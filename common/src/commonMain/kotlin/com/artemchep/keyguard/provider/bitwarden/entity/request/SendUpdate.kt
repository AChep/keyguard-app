package com.artemchep.keyguard.provider.bitwarden.entity.request

import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend

sealed interface SendUpdate {
    companion object;

    val source: BitwardenSend

    data class Modify(
        override val source: BitwardenSend,
        val sendId: String,
        val sendRequest: SendRequest,
    ) : SendUpdate

    data class Create(
        override val source: BitwardenSend,
        val sendRequest: SendRequest,
    ) : SendUpdate
}

/** @param passwordHash see [SendRequest.Companion.of]. */
fun SendUpdate.Companion.of(
    model: BitwardenSend,
    passwordHash: String?,
) = when {
    model.service.remote != null -> {
        SendUpdate.Modify(
            source = model,
            sendId = model.service.remote.id,
            sendRequest = SendRequest.of(
                model = model,
                passwordHash = passwordHash,
            ),
        )
    }

    else -> {
        SendUpdate.Create(
            source = model,
            sendRequest = SendRequest.of(
                model = model,
                passwordHash = passwordHash,
            ),
        )
    }
}
