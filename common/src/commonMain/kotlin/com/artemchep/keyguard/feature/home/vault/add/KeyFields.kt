package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.GeneratedGpgKey
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.feature.gpgkey.userids.GpgUserIdsState
import com.artemchep.keyguard.feature.navigation.state.onClick
import kotlinx.serialization.SerialName

@kotlinx.serialization.Serializable
data class SshKeyValue(
    @SerialName("privateKey")
    val privateKey: String,
    @SerialName("publicKey")
    val publicKey: String,
    @SerialName("fingerprint")
    val fingerprint: String,
)

data class SshKeyFieldState(
    val keyPair: SshKeyValue? = null,
    val onChange: (KeyPair) -> Unit,
    val onImport: () -> Unit,
)

data class GpgKeyFieldState(
    val gpgKey: GeneratedGpgKey? = null,
    val expiration: SupportingRow? = null,
    val identityManagement: SupportingRow? = null,
    val userIds: GpgUserIdsState? = null,
    val enabled: Boolean = true,
    val onChange: (GeneratedGpgKey) -> Unit,
    val onImport: () -> Unit,
) {
    data class SupportingRow(
        val value: String? = null,
        val text: String? = null,
        val onClick: (() -> Unit)? = null,
    )
}
