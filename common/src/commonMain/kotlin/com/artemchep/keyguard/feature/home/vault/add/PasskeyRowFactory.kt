package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.editor.BoundRow
import com.artemchep.keyguard.feature.editor.RowFactory
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlin.time.Instant

class PasskeyRowFactory : RowFactory<EditorItem.Passkey, DSecret.Login.Fido2Credentials> {
    @kotlinx.serialization.Serializable
    private data class PasskeyHolder(val data: PasskeyData? = null)

    @kotlinx.serialization.Serializable
    private data class PasskeyData(
        val credentialId: String,
        val keyType: String, // public-key
        val keyAlgorithm: String, // ECDSA
        val keyCurve: String, // P-256
        val keyValue: String,
        val rpId: String,
        val rpName: String?,
        val counter: Int?,
        val userHandle: String? = null,
        val userName: String? = null,
        val userDisplayName: String? = null,
        val discoverable: Boolean,
        val creationDate: Instant,
        val prfSecret: String? = null,
        val prfSecretWithoutUv: String? = null,
    )

    private fun PasskeyData.toDomain(elementId: ElementId): DSecret.Login.Fido2Credentials =
        DSecret.Login.Fido2Credentials(
            credentialId = credentialId,
            elementId = elementId,
            keyType = keyType,
            keyAlgorithm = keyAlgorithm,
            keyCurve = keyCurve,
            keyValue = keyValue,
            rpId = rpId,
            rpName = rpName,
            counter = counter,
            userHandle = userHandle,
            userName = userName,
            userDisplayName = userDisplayName,
            discoverable = discoverable,
            creationDate = creationDate,
            prfSecret = prfSecret,
            prfSecretWithoutUv = prfSecretWithoutUv,
        )

    override val type: String = "passkey"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.data")
    }

    override suspend fun RememberStateFlowScope.bind(
        key: String,
        initial: DSecret.Login.Fido2Credentials?,
    ): BoundRow<EditorItem.Passkey, DSecret.Login.Fido2Credentials> {
        val dataKey = "$key.data"
        val dataSink = mutablePersistedFlow(
            dataKey,
            serialize = { json, m: PasskeyHolder ->
                json.encodeToString(m)
            },
            deserialize = { json, m: String ->
                json.decodeFromString(m)
            },
        ) {
            val data = initial?.let {
                PasskeyData(
                    credentialId = it.credentialId,
                    keyType = it.keyType,
                    keyAlgorithm = it.keyAlgorithm,
                    keyCurve = it.keyCurve,
                    keyValue = it.keyValue,
                    rpId = it.rpId,
                    rpName = it.rpName,
                    counter = it.counter,
                    userHandle = it.userHandle,
                    userName = it.userName,
                    userDisplayName = it.userDisplayName,
                    discoverable = it.discoverable,
                    creationDate = it.creationDate,
                    prfSecret = it.prfSecret,
                    prfSecretWithoutUv = it.prfSecretWithoutUv,
                )
            }
            PasskeyHolder(data = data)
        }

        val stateFlow = dataSink
            .map { holder ->
                val passkey = holder.data?.toDomain(initial?.elementId ?: ElementId.Empty)
                EditorItem.Passkey.State(
                    passkey = passkey,
                )
            }
            .stateIn(screenScope)
        val item = EditorItem.Passkey(
            id = key,
            state = stateFlow,
        )
        return BoundRow(item) {
            dataSink.value.data?.toDomain(initial?.elementId ?: ElementId.Empty)
        }
    }
}
