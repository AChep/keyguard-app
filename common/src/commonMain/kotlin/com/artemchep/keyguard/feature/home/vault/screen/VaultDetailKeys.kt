package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.gpgagent.canEditGpgCertificate
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentFingerprint
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPrivateKeyArmored
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPublicKeyArmored
import com.artemchep.keyguard.common.service.gpgagent.parseGpgAgentMetadataOrNull
import com.artemchep.keyguard.common.service.gpgkeyserver.isEligibleForGpgKeyserverRefresh
import com.artemchep.keyguard.common.usecase.ChangeGpgKeyExpirationById
import com.artemchep.keyguard.common.usecase.GetGpgKeyserverConfig
import com.artemchep.keyguard.common.usecase.GetGpgKeyserverState
import com.artemchep.keyguard.common.usecase.GpgKeyExport
import com.artemchep.keyguard.common.usecase.GpgKeyPrivateExport
import com.artemchep.keyguard.common.usecase.GpgKeyPublicExport
import com.artemchep.keyguard.common.usecase.KeyCertificateExport
import com.artemchep.keyguard.common.usecase.KeyPrivateExport
import com.artemchep.keyguard.common.usecase.KeyPublicExport
import com.artemchep.keyguard.common.usecase.RefreshGpgPublicKeys
import com.artemchep.keyguard.common.usecase.UploadGpgPublicKey
import com.artemchep.keyguard.common.usecase.VerifyGpgPublicKey
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.generator.gpgkey.GpgKeyActions
import com.artemchep.keyguard.feature.home.vault.util.cipherChangeGpgKeyExpiryAction
import com.artemchep.keyguard.feature.home.vault.util.cipherRefreshGpgPublicKeyAction
import com.artemchep.keyguard.feature.home.vault.util.cipherUploadGpgPublicKeyAction
import com.artemchep.keyguard.feature.home.vault.util.cipherVerifyGpgPublicKeyAction
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.ui.FlatItemAction
import org.koin.core.scope.Scope

internal fun Scope.vaultDetailKeys() = VaultDetailKeys(
    keyPrivateExport = get(),
    keyPublicExport = get(),
    keyCertificateExport = get(),
    gpgKeyExport = get(),
    gpgPublicKeyExport = get(),
    gpgPrivateKeyExport = get(),
    changeGpgKeyExpirationById = get(),
    uploadGpgPublicKey = get(),
    getGpgKeyserverConfig = get(),
    getGpgKeyserverState = get(),
    refreshGpgPublicKeys = get(),
    verifyGpgPublicKey = get(),
)

internal class VaultDetailKeys(
    val keyPrivateExport: KeyPrivateExport,
    val keyPublicExport: KeyPublicExport,
    val keyCertificateExport: KeyCertificateExport,
    val gpgKeyExport: GpgKeyExport,
    val gpgPublicKeyExport: GpgKeyPublicExport,
    val gpgPrivateKeyExport: GpgKeyPrivateExport,
    val changeGpgKeyExpirationById: ChangeGpgKeyExpirationById,
    val uploadGpgPublicKey: UploadGpgPublicKey,
    val getGpgKeyserverConfig: GetGpgKeyserverConfig,
    val getGpgKeyserverState: GetGpgKeyserverState,
    val refreshGpgPublicKeys: RefreshGpgPublicKeys,
    val verifyGpgPublicKey: VerifyGpgPublicKey,
) {
    fun menu(
        access: VaultDetailAccess,
        parser: GpgPublicKeyParser,
        confirmations: ConfirmationRouteFactory,
        createSshKey: FlatItemAction?,
    ): List<FlatItemAction> = with(access.binding) {
        val cipher = access.cipher
        val publicKey = cipher.getGpgAgentPublicKeyArmored()?.takeIf(String::isNotBlank)
        buildList {
            if (publicKey != null && access.canEdit && canChangeExpiry(cipher, parser)) {
                add(
                    cipherChangeGpgKeyExpiryAction(
                        isCurrent = ::isCurrent,
                        gpgPublicKeyParser = parser,
                        changeGpgKeyExpirationById = changeGpgKeyExpirationById,
                        cipher = cipher,
                    ).verify(access.verify),
                )
            }
            createSshKey?.let(::add)
            if (publicKey != null && !cipher.getGpgAgentFingerprint().isNullOrBlank()) {
                add(
                    cipherVerifyGpgPublicKeyAction(verifyGpgPublicKey = verifyGpgPublicKey, cipher = cipher).verify(
                        access.verify,
                    ),
                )
            }
            if (access.canEdit && cipher.isEligibleForGpgKeyserverRefresh()) {
                add(
                    cipherRefreshGpgPublicKeyAction(
                        confirmationRouteFactory = confirmations,
                        refreshGpgPublicKeys = refreshGpgPublicKeys,
                        cipher = cipher,
                    ).verify(access.verify),
                )
            }
            if (publicKey != null) {
                add(
                    cipherUploadGpgPublicKeyAction(
                        confirmationRouteFactory = confirmations,
                        uploadGpgPublicKey = uploadGpgPublicKey,
                        getGpgKeyserverConfig = getGpgKeyserverConfig,
                        gpgPublicKeyParser = parser,
                        cipher = cipher,
                    ).verify(access.verify),
                )
                if (!access.hidePasswords) {
                    saveKeys(cipher, publicKey)?.let { add(it.verify(access.verify)) }
                }
            }
        }
    }

    private fun canChangeExpiry(
        cipher: DSecret,
        parser: GpgPublicKeyParser,
    ): Boolean = cipher.type == DSecret.Type.GpgKey && parser.isSupported && supportsExpiryEdit(cipher)

    private fun supportsExpiryEdit(cipher: DSecret): Boolean =
        changeGpgKeyExpirationById.isSupported && canEditGpgCertificate(
            privateKeyArmored = cipher.getGpgAgentPrivateKeyArmored(),
            fingerprint = cipher.getGpgAgentFingerprint(),
            metadata = cipher.parseGpgAgentMetadataOrNull(),
        )

    private fun RememberStateFlowScope.saveKeys(
        cipher: DSecret,
        publicKey: String,
    ): FlatItemAction? {
        val privateKey = cipher.getGpgAgentPrivateKeyArmored()?.takeIf(String::isNotBlank) ?: return null
        return GpgKeyActions.saveKeys(
            request = GpgKeyExport.Request(
                fingerprint = cipher.getGpgAgentFingerprint().orEmpty(),
                publicKeyArmored = publicKey,
                privateKeyArmored = privateKey,
            ),
            gpgKeyExport = gpgKeyExport,
        )
    }
}
