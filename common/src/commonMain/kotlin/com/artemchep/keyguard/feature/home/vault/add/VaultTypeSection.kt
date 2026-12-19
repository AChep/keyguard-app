package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.feature.editor.RepeatableRows
import com.artemchep.keyguard.feature.editor.model.EditorItem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** Only the active item type creates controls or contributes values to a save. */
internal sealed class VaultTypeSection(
    val type: DSecret.Type,
    val items: Flow<List<EditorItem>>,
    val ready: Flow<Boolean> = flowOf(true),
) {
    class Login(
        controls: List<EditorItem>,
        val uris: RepeatableRows<EditorItem, DSecret.Uri>,
        val passkeys: RepeatableRows<EditorItem, DSecret.Login.Fido2Credentials>,
    ) : VaultTypeSection(
        DSecret.Type.Login,
        combine(passkeys.items, uris.items) { keys, urls -> controls + keys + urls },
        combine(passkeys.ready, uris.ready) { keys, urls -> keys && urls },
    )

    class Ssh(
        controls: List<EditorItem>,
        val key: () -> CreateRequest.SshKey,
        val bookmarks: RepeatableRows<EditorItem, DSecret.SshKey.Bookmark>,
    ) : VaultTypeSection(
        DSecret.Type.SshKey,
        bookmarks.items.map { controls + it },
        bookmarks.ready,
    )

    class Gpg(
        controls: List<EditorItem>,
        val key: () -> CreateRequest.GpgKey?,
        enabled: Flow<Boolean>,
    ) : VaultTypeSection(DSecret.Type.GpgKey, flowOf(controls), enabled)

    class Simple(
        type: DSecret.Type,
        controls: List<EditorItem>,
    ) : VaultTypeSection(type, flowOf(controls))
}

internal suspend fun VaultPage.typeSection(note: List<EditorItem>): VaultTypeSection {
    val type = args.editorType
    val dateFormatter = dependencies.dateFormatter
    return with(fields) {
        when (type) {
            DSecret.Type.Login -> loginSection()

            DSecret.Type.SshKey -> sshSection()

            DSecret.Type.GpgKey -> gpgSection(note)

            DSecret.Type.SecureNote -> VaultTypeSection.Simple(type, note)

            DSecret.Type.Card -> VaultTypeSection.Simple(type, produceCardSection(form, args))

            DSecret.Type.Identity -> VaultTypeSection.Simple(type, produceIdentitySection(form, args))

            DSecret.Type.BankAccount -> VaultTypeSection.Simple(type, produceBankAccountSection(form, args))

            DSecret.Type.DriversLicense ->
                VaultTypeSection.Simple(type, produceDriversLicenseSection(form, args, dateFormatter))

            DSecret.Type.Passport -> VaultTypeSection.Simple(type, producePassportSection(form, args, dateFormatter))

            DSecret.Type.None, DSecret.Type.Environment -> VaultTypeSection.Simple(type, emptyList())
        }
    }
}

private suspend fun VaultPage.loginSection() = with(dependencies) {
    val profileFlow = getProfiles().combine(owner) { profiles, data ->
        profiles.firstOrNull { it.accountId == data.accountId }
    }.distinctUntilChanged()
    val controls = fields.produceLoginSection(
        form = form,
        args = args,
        profileFlow = profileFlow,
        copyText = fields.copier(),
        getGravatarUrl = getGravatarUrl,
        otpMigrationService = otpMigrationService,
        confirmationRouteFactory = confirmationRouteFactory,
    )
    VaultTypeSection.Login(controls, uris(), passkeys())
}

private suspend fun VaultPage.sshSection() = with(dependencies) {
    val sshKeyHolder = fields.produceSshKeySection(
        args = args,
        textService = textService,
        fileService = fileService,
        sshKeyImportService = sshKeyImportService,
        sshCertificateParser = sshCertificateParser,
        dateFormatter = dateFormatter,
        showMessage = showMessage,
        filePickerIntentSink = filePickerEvents,
        confirmationRouteFactory = confirmationRouteFactory,
    )
    VaultTypeSection.Ssh(sshKeyHolder.items, sshKeyHolder.capture, bookmarks())
}

private suspend fun VaultPage.gpgSection(note: List<EditorItem>) = with(dependencies) {
    val gpgKeyHolder = fields.produceGpgKeySection(
        args = args,
        getCiphers = getCiphers,
        textService = textService,
        fileService = fileService,
        dateFormatter = dateFormatter,
        gpgKeyImportService = gpgKeyImportService,
        gpgKeyEditorImportReconciler = gpgKeyEditorImportReconciler,
        gpgPublicKeyParser = gpgPublicKeyParser,
        gpgKeyExpirationService = gpgKeyExpirationService,
        gpgUserIdReplacementService = gpgUserIdReplacementService,
        gpgUserIdUpdateService = gpgUserIdUpdateService,
        gpgUserIdRevocationService = gpgUserIdRevocationService,
        showMessage = showMessage,
        filePickerIntentSink = filePickerEvents,
        confirmationRouteFactory = confirmationRouteFactory,
    )
    VaultTypeSection.Gpg(note + gpgKeyHolder.items, gpgKeyHolder.capture, gpgKeyHolder.saveEnabled)
}
