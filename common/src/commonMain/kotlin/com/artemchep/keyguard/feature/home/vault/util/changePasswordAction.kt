package com.artemchep.keyguard.feature.home.vault.util

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNotifications
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Merge
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import com.artemchep.keyguard.common.exception.NativePurgeRefusedException
import com.artemchep.keyguard.common.exception.PasswordMismatchException
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.biFlatTap
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.FolderOwnership2
import com.artemchep.keyguard.common.model.GpgKeyserverVerificationStatus
import com.artemchep.keyguard.common.model.GpgKeyserverVerifyStatus
import com.artemchep.keyguard.common.model.PatchWatchtowerAlertCipherRequest
import com.artemchep.keyguard.common.model.RefreshGpgPublicKeysRequest
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.UploadGpgPublicKeyRequest
import com.artemchep.keyguard.common.model.UploadGpgPublicKeyResult
import com.artemchep.keyguard.common.model.VerifyGpgPublicKeyRequest
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.parsePrimaryKeyInfo
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentFingerprint
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPublicKeyArmored
import com.artemchep.keyguard.common.usecase.ArchiveCipherById
import com.artemchep.keyguard.common.usecase.ChangeCipherNameById
import com.artemchep.keyguard.common.usecase.ChangeCipherPasswordById
import com.artemchep.keyguard.common.usecase.ChangeCipherTagsById
import com.artemchep.keyguard.common.usecase.CipherMerge
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.CopyCipherById
import com.artemchep.keyguard.common.usecase.GetGpgKeyserverConfig
import com.artemchep.keyguard.common.usecase.MoveCipherToFolderById
import com.artemchep.keyguard.common.usecase.PatchWatchtowerAlertCipher
import com.artemchep.keyguard.common.usecase.RePromptCipherById
import com.artemchep.keyguard.common.usecase.RefreshGpgPublicKeys
import com.artemchep.keyguard.common.usecase.RemoveCipherById
import com.artemchep.keyguard.common.usecase.RestoreCipherById
import com.artemchep.keyguard.common.usecase.TrashCipherById
import com.artemchep.keyguard.common.usecase.UnarchiveCipherById
import com.artemchep.keyguard.common.usecase.UploadGpgPublicKey
import com.artemchep.keyguard.common.usecase.VerifyGpgPublicKey
import com.artemchep.keyguard.common.util.StringComparatorIgnoreCase
import com.artemchep.keyguard.feature.auth.keyguard.awaitKeyguardAuthorityPassword
import com.artemchep.keyguard.feature.auth.nativeaccount.requestNativeApproval
import com.artemchep.keyguard.feature.cliagent.history.CliAgentHistoryRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.folder.FolderConfirmationResult
import com.artemchep.keyguard.feature.confirmation.folder.FolderConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.confirmation.organization.OrganizationConfirmationResult
import com.artemchep.keyguard.feature.confirmation.organization.OrganizationConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.confirmation.tags.TagsConfirmationResult
import com.artemchep.keyguard.feature.confirmation.tags.TagsConfirmationRoute
import com.artemchep.keyguard.feature.environments.mount.EnvironmentMountRoute
import com.artemchep.keyguard.feature.export.ExportRoute
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.LeAddRoute
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewPasswordHistoryRoute
import com.artemchep.keyguard.feature.home.vault.screen.content.bankAccountTypeTitle
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.feature.send.add.SendAddRoute
import com.artemchep.keyguard.feature.sshagent.history.SshAgentHistoryRoute
import com.artemchep.keyguard.platform.LeSystem
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.AnimatedTotalCounterBadge
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.KeyguardGpgVerifyIdentity
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.icons.iconSmall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

fun RememberStateFlowScope.cipherEnableConfirmAccessAction(
    rePromptCipherById: RePromptCipherById,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    FlatItemAction(
        id = "cipher.enableConfirmAccess",
        icon = Icons.Filled.Lock,
        title = Res.string.ciphers_action_enable_auth_reprompt_title.wrap(),
        onClick = {
            before?.invoke()

            val filteredCipherIds = ciphers
                .asSequence()
                .filter { !it.reprompt }
                .map { it.id }
                .toSet()
            rePromptCipherById(
                filteredCipherIds,
                true,
            )
                .launchIn(appScope)
        },
    )
}

fun RememberStateFlowScope.cipherDisableConfirmAccessAction(
    rePromptCipherById: RePromptCipherById,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    FlatItemAction(
        id = "cipher.disableConfirmAccess",
        icon = Icons.Outlined.LockOpen,
        title = Res.string.ciphers_action_disable_auth_reprompt_title.wrap(),
        onClick = {
            before?.invoke()

            val filteredCipherIds = ciphers
                .asSequence()
                .filter { it.reprompt }
                .map { it.id }
                .toSet()
            rePromptCipherById(
                filteredCipherIds,
                false,
            )
                .biFlatTap(
                    ifException = {
                        ioEffect { after?.invoke(false) }
                    },
                    ifSuccess = {
                        ioEffect { after?.invoke(true) }
                    },
                )
                .launchIn(appScope)
        },
    )
}

fun RememberStateFlowScope.cipherEditAction(
    cipher: DSecret,
    behavior: AddRoute.Args.Behavior = AddRoute.Args.Behavior(),
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.Edit)
    val title = Res.string.ciphers_action_edit_title.wrap()
    FlatItemAction(
        id = "cipher.edit",
        leading = icon,
        title = title,
        onClick = {
            before?.invoke()

            val route = LeAddRoute(
                args = AddRoute.Args(
                    behavior = behavior,
                    initialValue = cipher,
                ),
            )
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
            // TODO: Where do I put 'after' callback?
        },
    )
}

fun RememberStateFlowScope.cipherMergeIntoAction(
    cipherMerge: CipherMerge,
    ciphers: List<DSecret>,
    behavior: AddRoute.Args.Behavior = AddRoute.Args.Behavior(),
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.Merge)
    val title = Res.string.ciphers_action_merge_title.wrap()
    FlatItemAction(
        id = "cipher.mergeInto",
        leading = icon,
        title = title,
        onClick = {
            before?.invoke()
            cipherMergeInto(
                cipherMerge = cipherMerge,
                ciphers = ciphers,
                behavior = behavior,
            )
            // TODO: Where do I put 'after' callback?
        },
    )
}

fun RememberStateFlowScope.cipherMergeInto(
    cipherMerge: CipherMerge,
    ciphers: List<DSecret>,
    behavior: AddRoute.Args.Behavior = AddRoute.Args.Behavior(),
) = kotlin.run {
    val cipher = cipherMerge.invoke(ciphers)
    val type = ciphers.firstOrNull()?.type
    val route = LeAddRoute(
        args = AddRoute.Args(
            behavior = behavior,
            initialValue = cipher,
            ownershipRo = false,
            type = type,
            merge = AddRoute.Args.Merge(
                ciphers = ciphers,
            ),
        ),
    )
    val intent = NavigationIntent.NavigateToRoute(route)
    navigate(intent)
}

fun RememberStateFlowScope.cipherExportAction(
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val iconImageVector = Icons.Outlined.SaveAlt
    val title = Res.string.ciphers_action_export_title.wrap()
    FlatItemAction(
        id = "cipher.export",
        icon = iconImageVector,
        title = title,
        onClick = {
            before?.invoke()

            val route = ExportRoute(
                args = ExportRoute.Args(
                    filter = DFilter.Or(
                        filters = ciphers
                            .map { cipher ->
                                DFilter.ById(
                                    id = cipher.id,
                                    what = DFilter.ById.What.CIPHER,
                                )
                            },
                    ),
                ),
            )
            val intent = NavigationIntent.NavigateToRoute(route)
            ExportRoute.navigate(
                intent = intent,
                navigate = ::navigate,
            )
        },
    )
}

fun RememberStateFlowScope.cipherUploadGpgPublicKeyAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    uploadGpgPublicKey: UploadGpgPublicKey,
    getGpgKeyserverConfig: GetGpgKeyserverConfig,
    gpgPublicKeyParser: GpgPublicKeyParser,
    cipher: DSecret,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.CloudUpload)
    FlatItemAction(
        id = "cipher.uploadGpgPublicKey",
        leading = icon,
        title = Res.string.ciphers_action_upload_gpg_public_key_title.wrap(),
        onClick = {
            before?.invoke()

            action {
                val config = getGpgKeyserverConfig().first()
                val emails = if (config.supportsEmailVerification && gpgPublicKeyParser.isSupported) {
                    withContext(Dispatchers.Default) {
                        cipher.getGpgAgentPublicKeyEmails(gpgPublicKeyParser)
                    }
                } else {
                    emptyList()
                }

                val route = confirmationRouteFactory.registerRouteResultReceiver(
                    args = uploadGpgPublicKeyConfirmationArgs(emails),
                ) { result ->
                    if (result !is ConfirmationResult.Confirm) {
                        return@registerRouteResultReceiver
                    }

                    val verifyEmails = emails
                        .filterTo(mutableSetOf()) { email ->
                            result.data[email] as? Boolean == true
                        }
                    uploadGpgPublicKey(
                        UploadGpgPublicKeyRequest(
                            cipherId = cipher.id,
                            accountId = cipher.accountId,
                            verifyEmails = verifyEmails,
                        ),
                    )
                        .biFlatTap(
                            ifException = { e ->
                                ioEffect {
                                    message(e)
                                    after?.invoke(false)
                                }
                            },
                            ifSuccess = { uploadResult ->
                                ioEffect {
                                    message(uploadGpgPublicKeySuccessMessage(uploadResult))
                                    after?.invoke(true)
                                }
                            },
                        )
                        .attempt()
                        .launchIn(appScope)
                }
                navigate(NavigationIntent.NavigateToRoute(route))
            }
        },
    )
}

/** The [emails] are offered as checkboxes to request a verification e-mail for. */
private suspend fun RememberStateFlowScope.uploadGpgPublicKeyConfirmationArgs(
    emails: List<String>,
): ConfirmationRoute.Args {
    val message = listOfNotNull(
        translate(Res.string.ciphers_action_upload_gpg_public_key_confirmation_text),
        translate(Res.string.ciphers_action_upload_gpg_public_key_confirmation_verify_text)
            .takeIf { emails.isNotEmpty() },
    ).joinToString(separator = "\n\n")
    return ConfirmationRoute.Args(
        title = translate(Res.string.ciphers_action_upload_gpg_public_key_confirmation_title),
        message = message,
        items = emails
            .map { email ->
                ConfirmationRoute.Args.Item.BooleanItem(
                    key = email,
                    title = email,
                    value = false,
                )
            },
    )
}

private suspend fun RememberStateFlowScope.uploadGpgPublicKeySuccessMessage(
    result: UploadGpgPublicKeyResult,
): ToastMessage {
    val requested = result.verificationRequestedEmails.size
    val text = when {
        requested > 0 -> translate(
            Res.plurals.gpg_keyserver_upload_verify_requested_plural,
            requested,
            requested,
        )

        result.alreadyPublishedEmails.isNotEmpty() -> translate(
            Res.string.gpg_keyserver_upload_verify_already_published_text,
        )

        else -> null
    }
    return ToastMessage(
        title = translate(Res.string.gpg_keyserver_upload_success_title),
        text = text,
        type = ToastMessage.Type.SUCCESS,
    )
}

/** E-mail addresses of the item's public GPG key, empty if missing or unparsable. */
private fun DSecret.getGpgAgentPublicKeyEmails(
    parser: GpgPublicKeyParser,
): List<String> {
    val armored = getGpgAgentPublicKeyArmored()
        ?.takeIf { it.isNotBlank() }
        ?: return emptyList()
    return parser.parsePrimaryKeyInfo(armored, getGpgAgentFingerprint())
        ?.emails
        .orEmpty()
        .distinctBy { it.lowercase() }
}

fun RememberStateFlowScope.cipherRefreshGpgPublicKeyAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    refreshGpgPublicKeys: RefreshGpgPublicKeys,
    cipher: DSecret,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.Refresh)
    FlatItemAction(
        id = "cipher.refreshGpgPublicKey",
        leading = icon,
        title = Res.string.ciphers_action_refresh_gpg_public_key_title.wrap(),
        onClick = {
            before?.invoke()

            action {
                val route = confirmationRouteFactory.registerRouteResultReceiver(
                    args = ConfirmationRoute.Args(
                        title = translate(Res.string.ciphers_action_refresh_gpg_public_key_confirmation_title),
                        message = translate(Res.string.ciphers_action_refresh_gpg_public_key_confirmation_text),
                    ),
                ) { result ->
                    if (result !is ConfirmationResult.Confirm) {
                        return@registerRouteResultReceiver
                    }

                    refreshGpgPublicKeys(
                        RefreshGpgPublicKeysRequest(
                            cipherIds = setOf(cipher.id),
                            accountId = cipher.accountId,
                        ),
                    )
                        .biFlatTap(
                            ifException = { e ->
                                ioEffect {
                                    message(e)
                                    after?.invoke(false)
                                }
                            },
                            ifSuccess = { result ->
                                ioEffect {
                                    val feedback = result.toFeedback()
                                    message(
                                        ToastMessage(
                                            title = translate(feedback.title),
                                            type = feedback.type,
                                        ),
                                    )
                                    after?.invoke(feedback.type == ToastMessage.Type.SUCCESS)
                                }
                            }
                        )
                        .attempt()
                        .launchIn(appScope)
                }
                navigate(NavigationIntent.NavigateToRoute(route))
            }
        },
    )
}

fun RememberStateFlowScope.cipherVerifyGpgPublicKeyAction(
    verifyGpgPublicKey: VerifyGpgPublicKey,
    cipher: DSecret,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.KeyguardGpgVerifyIdentity)
    FlatItemAction(
        id = "cipher.verifyGpgPublicKey",
        leading = icon,
        title = Res.string.ciphers_action_verify_gpg_public_key_title.wrap(),
        onClick = {
            before?.invoke()

            verifyGpgPublicKey(
                VerifyGpgPublicKeyRequest(
                    cipherId = cipher.id,
                    accountId = cipher.accountId,
                ),
            )
                .biFlatTap(
                    ifException = { e ->
                        ioEffect {
                            message(e)
                            after?.invoke(false)
                        }
                    },
                    ifSuccess = { result ->
                        ioEffect {
                            val verified = result.overall == GpgKeyserverVerificationStatus.VERIFIED
                            message(
                                ToastMessage(
                                    title = translate(result.toastTitle()),
                                    type = when (result.overall) {
                                        GpgKeyserverVerificationStatus.VERIFIED ->
                                            ToastMessage.Type.SUCCESS

                                        GpgKeyserverVerificationStatus.REVOKED ->
                                            ToastMessage.Type.ERROR

                                        GpgKeyserverVerificationStatus.UNKNOWN,
                                        GpgKeyserverVerificationStatus.NOT_FOUND,
                                        GpgKeyserverVerificationStatus.FOUND_UNVERIFIED ->
                                            ToastMessage.Type.INFO
                                    },
                                ),
                            )
                            after?.invoke(verified)
                        }
                    },
                )
                .attempt()
                .launchIn(appScope)
        },
    )
}

private fun GpgKeyserverVerifyStatus.toastTitle() = when (overall) {
    GpgKeyserverVerificationStatus.UNKNOWN ->
        Res.string.gpg_keyserver_verify_unknown_title

    GpgKeyserverVerificationStatus.NOT_FOUND ->
        Res.string.gpg_keyserver_verify_not_found_title

    GpgKeyserverVerificationStatus.FOUND_UNVERIFIED ->
        Res.string.gpg_keyserver_verify_unverified_title

    GpgKeyserverVerificationStatus.VERIFIED ->
        Res.string.gpg_keyserver_verify_verified_title

    GpgKeyserverVerificationStatus.REVOKED ->
        Res.string.gpg_keyserver_verify_revoked_title
}

fun RememberStateFlowScope.cipherSendAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    data class SendItem(
        val name: TextHolder,
        val value: TextHolder,
    )

    data class SendItemTranslated(
        val name: String,
        val value: String,
    )

    fun createSendItemOrNull(
        name: TextHolder,
        value: String?,
    ): SendItem? {
        if (value.isNullOrBlank()) {
            return null
        }
        return SendItem(
            name = name,
            value = TextHolder.Value(value),
        )
    }

    suspend fun SequenceScope<SendItem?>.yieldCipherLoginItems(login: DSecret.Login?) {
        if (login == null) return
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.username),
            value = login.username,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.password),
            value = login.password,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.one_time_password_authenticator_key),
            value = login.totpRaw.orEmpty(),
        ).let { yield(it) }
    }

    suspend fun SequenceScope<SendItem?>.yieldCipherCardItems(card: DSecret.Card?) {
        if (card == null) return
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.cardholder_name),
            value = card.cardholderName,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.card_type),
            value = card.brand,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.card_number),
            value = card.number,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.card_expiry_month),
            value = card.expMonth,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.card_expiry_year),
            value = card.expYear,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.card_cvv),
            value = card.code,
        ).let { yield(it) }
    }

    suspend fun SequenceScope<SendItem?>.yieldCipherIdentityItems(identity: DSecret.Identity?) {
        if (identity == null) return
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.identity_title),
            value = identity.title,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.identity_first_name),
            value = identity.firstName,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.identity_middle_name),
            value = identity.middleName,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.identity_last_name),
            value = identity.lastName,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.address1),
            value = identity.address1,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.address2),
            value = identity.address2,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.address3),
            value = identity.address3,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.city),
            value = identity.city,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.state),
            value = identity.state,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.postal_code),
            value = identity.postalCode,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.country),
            value = identity.country,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.company),
            value = identity.company,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.email),
            value = identity.email,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.phone_number),
            value = identity.phone,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.ssn),
            value = identity.ssn,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.username),
            value = identity.username,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.passport_number),
            value = identity.passportNumber,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.license_number),
            value = identity.licenseNumber,
        ).let { yield(it) }
    }

    suspend fun SequenceScope<SendItem?>.yieldCipherSshKeyItems(sshKey: DSecret.SshKey?) {
        if (sshKey == null) return
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.private_key),
            value = sshKey.privateKey,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.public_key),
            value = sshKey.publicKey,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.fingerprint),
            value = sshKey.fingerprint,
        ).let { yield(it) }
    }

    suspend fun SequenceScope<SendItem?>.yieldCipherBankAccountItems(bankAccount: DSecret.BankAccount?) {
        if (bankAccount == null) return
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.bank_account_bank_name),
            value = bankAccount.bankName,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.bank_account_name_on_account),
            value = bankAccount.nameOnAccount,
        ).let { yield(it) }
        bankAccount.accountType
            ?.takeUnless { it.isBlank() }
            ?.let { accountType ->
                SendItem(
                    name = TextHolder.Res(Res.string.bank_account_type),
                    value = bankAccountTypeTitle(accountType),
                )
            }
            .let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.bank_account_number),
            value = bankAccount.accountNumber,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.bank_account_routing_number),
            value = bankAccount.routingNumber,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.bank_account_branch_number),
            value = bankAccount.branchNumber,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.bank_account_pin),
            value = bankAccount.pin,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.bank_account_swift_code),
            value = bankAccount.swiftCode,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.bank_account_iban),
            value = bankAccount.iban,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.bank_account_phone),
            value = bankAccount.bankContactPhone,
        ).let { yield(it) }
    }

    suspend fun SequenceScope<SendItem?>.yieldCipherDriversLicenseItems(driversLicense: DSecret.DriversLicense?) {
        if (driversLicense == null) return
        listOf(
            Res.string.identity_first_name to driversLicense.firstName,
            Res.string.identity_middle_name to driversLicense.middleName,
            Res.string.identity_last_name to driversLicense.lastName,
            Res.string.license_number to driversLicense.licenseNumber,
            Res.string.date_of_birth to driversLicense.dateOfBirth,
            Res.string.issuing_country to driversLicense.issuingCountry,
            Res.string.drivers_license_issuing_state to driversLicense.issuingState,
            Res.string.issuing_authority to driversLicense.issuingAuthority,
            Res.string.issue_date to driversLicense.issueDate,
            Res.string.expiration_date to driversLicense.expirationDate,
            Res.string.drivers_license_class to driversLicense.licenseClass,
        ).forEach { (name, value) ->
            createSendItemOrNull(
                name = TextHolder.Res(name),
                value = value,
            ).let { yield(it) }
        }
    }

    suspend fun SequenceScope<SendItem?>.yieldCipherPassportItems(passport: DSecret.Passport?) {
        if (passport == null) return
        listOf(
            Res.string.identity_first_name to passport.givenName,
            Res.string.identity_last_name to passport.surname,
            Res.string.date_of_birth to passport.dateOfBirth,
            Res.string.passport_sex to passport.sex,
            Res.string.passport_birth_place to passport.birthPlace,
            Res.string.passport_nationality to passport.nationality,
            Res.string.passport_number to passport.passportNumber,
            Res.string.passport_type to passport.passportType,
            Res.string.passport_national_identification_number to passport.nationalIdentificationNumber,
            Res.string.issuing_country to passport.issuingCountry,
            Res.string.issuing_authority to passport.issuingAuthority,
            Res.string.issue_date to passport.issueDate,
            Res.string.expiration_date to passport.expirationDate,
        ).forEach { (name, value) ->
            createSendItemOrNull(
                name = TextHolder.Res(name),
                value = value,
            ).let { yield(it) }
        }
    }

    suspend fun SequenceScope<SendItem?>.yieldCipherGpgKeyItems(gpgKey: DSecret.GpgKey?) {
        if (gpgKey == null) return
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.gpg_key_secret_key),
            value = gpgKey.privateKeyArmored,
        ).let { yield(it) }
        createSendItemOrNull(
            name = TextHolder.Res(Res.string.public_key),
            value = gpgKey.publicKeyArmored,
        ).let { yield(it) }
    }

    suspend fun SequenceScope<SendItem?>.yieldCipherItems(cipher: DSecret) {
        yieldCipherLoginItems(cipher.login)
        yieldCipherCardItems(cipher.card)
        yieldCipherIdentityItems(cipher.identity)
        yieldCipherSshKeyItems(cipher.sshKey)
        yieldCipherBankAccountItems(cipher.bankAccount)
        yieldCipherDriversLicenseItems(cipher.driversLicense)
        yieldCipherPassportItems(cipher.passport)
        yieldCipherGpgKeyItems(cipher.gpgKey)

        // Urls
        cipher.uris.forEach { uri ->
            val item = SendItem(
                name = TextHolder.Res(Res.string.uri),
                value = TextHolder.Value(uri.uri),
            )
            yield(item)
        }

        // Custom fields
        cipher.fields.forEach { field ->
            val item = createSendItemOrNull(
                name = TextHolder.Value(field.name.orEmpty()),
                value = field.value,
            )
            yield(item)
        }

        // Note
        val noteItem = createSendItemOrNull(
            name = TextHolder.Res(Res.string.notes),
            value = cipher.notes,
        )
        yield(noteItem)
    }

    val sendTitle = ciphers
        .joinToString { cipher -> cipher.name }
    FlatItemAction(
        id = "cipher.send",
        leading = iconSmall(Icons.AutoMirrored.Outlined.Send, Icons.Outlined.Add),
        title = Res.string.text_action_send_title.wrap(),
        onClick = onClick {
            before?.invoke()

            val fields = sequence {
                // Add each of the cipher items to the
                // cipher builder.
                ciphers.forEach { cipher ->
                    yieldCipherItems(cipher)
                }
            }
                .filterNotNull()
                .toList()
                .map {
                    SendItemTranslated(
                        name = translate(it.name),
                        value = translate(it.value),
                    )
                }
                .associateBy {
                    Uuid.random().toString()
                }
            val items = fields
                .map { (key, value) ->
                    ConfirmationRoute.Args.Item.BooleanItem(
                        key = key,
                        title = value.name,
                        text = value.value,
                        textMaxLines = 4,
                        value = false,
                    )
                }

            val route = confirmationRouteFactory.registerRouteResultReceiver(
                args = ConfirmationRoute.Args(
                    icon = icon(Icons.AutoMirrored.Outlined.Send, Icons.Outlined.Add),
                    title = translate(Res.string.text_action_send_title),
                    subtitle = sendTitle,
                    items = items,
                ),
            ) { result ->
                if (result is ConfirmationResult.Confirm) {
                    val selectedFields = fields
                        .mapNotNull { (key, value) ->
                            val checked = result.data[key] as? Boolean
                                ?: return@mapNotNull null
                            value.takeIf { checked }
                        }

                    val sendText = selectedFields
                        .flatMap { (name, value) ->
                            sequence {
                                yield("$name:")
                                yield(value)
                                yield("")
                            }
                        }
                        .joinToString(separator = LeSystem.lineSeparator)
                        .trimEnd()
                    val args = SendAddRoute.Args(
                        type = DSend.Type.Text,
                        name = sendTitle,
                        text = sendText,
                    )
                    val route = SendAddRoute(args)
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                }

                val success = result is ConfirmationResult.Confirm
                after?.invoke(success)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

fun RememberStateFlowScope.cipherCopyToAction(
    copyCipherById: CopyCipherById,
    ciphers: List<DSecret>,
    isCurrent: () -> Boolean = { true },
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val iconImageVector = Icons.Outlined.FileCopy
    val title = Res.string.ciphers_action_copy_title.wrap()
    FlatItemAction(
        id = "cipher.copyTo",
        icon = iconImageVector,
        title = title,
        onClick = onClick {
            before?.invoke()

            val route = registerRouteResultReceiver(
                route = OrganizationConfirmationRoute(
                    args = OrganizationConfirmationRoute.Args(
                        decor = OrganizationConfirmationRoute.Args.Decor(
                            title = translate(title),
                            icon = iconImageVector,
                        ),
                        accountChangeWarnings = cipherCopyWarnings(ciphers) { translate(it) },
                    ),
                ),
            ) { result ->
                val confirmed = (result as? OrganizationConfirmationResult.Confirm)?.takeIf { isCurrent() }
                if (confirmed != null) {
                    val ownership = CreateRequest.Ownership2(
                        accountId = confirmed.accountId,
                        folder = confirmed.folderId,
                        organizationId = confirmed.organizationId,
                        collectionIds = confirmed.collectionsIds,
                    )
                    val cipherIdsToOwnership = ciphers
                        .associate { cipher ->
                            cipher.id to ownership
                        }
                    copyCipherById(cipherIdsToOwnership)
                        .launchIn(appScope)
                }
                after?.invoke(confirmed != null)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

fun RememberStateFlowScope.cipherMoveToFolderAction(
    moveCipherToFolderById: MoveCipherToFolderById,
    accountId: AccountId,
    ciphers: List<DSecret>,
    isCurrent: () -> Boolean = { true },
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.Folder)
    val title = Res.string.ciphers_action_change_folder_title.wrap()
    FlatItemAction(
        id = "cipher.moveToFolder",
        leading = icon,
        title = title,
        onClick = {
            before?.invoke()

            val blacklistedFolderIds = ciphers
                .asSequence()
                .map { it.folderId }
                .toSet()
                // only if has one value
                .takeIf { it.size == 1 }
                .orEmpty()
            val route = registerRouteResultReceiver(
                route = FolderConfirmationRoute(
                    args = FolderConfirmationRoute.Args(
                        accountId = accountId,
                        blacklistedFolderIds = blacklistedFolderIds,
                    ),
                ),
            ) { result ->
                val confirmed = (result as? FolderConfirmationResult.Confirm)?.takeIf { isCurrent() }
                if (confirmed != null) {
                    // Filter out the ciphers that already have the
                    // target folder. This is just to speed up the
                    // change process.
                    val cipherIds = when (val info = confirmed.folderInfo) {
                        is FolderInfo.None,
                        is FolderInfo.Id,
                            -> {
                            val newFolderId = when (info) {
                                is FolderInfo.None -> null
                                is FolderInfo.Id -> info.id
                                else -> error("Unreachable statement!")
                            }
                            ciphers
                                .asSequence()
                                .filter { it.folderId != newFolderId }
                        }

                        is FolderInfo.New -> {
                            ciphers
                                .asSequence()
                        }
                    }
                        // Just in case we messed up before, make sure that
                        // the ciphers all belong to the target account.
                        .filter { it.accountId == accountId.id }
                        .map { it.id }
                        .toSet()
                    val destination = FolderOwnership2(
                        accountId = accountId.id,
                        folder = confirmed.folderInfo,
                    )
                    moveCipherToFolderById(
                        cipherIds,
                        destination,
                    )
                        .launchIn(appScope)
                }
                after?.invoke(confirmed != null)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

fun RememberStateFlowScope.cipherChangeNameAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    changeCipherNameById: ChangeCipherNameById,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.Edit)
    val title = if (ciphers.size > 1) {
        Res.string.ciphers_action_change_names_title
    } else {
        Res.string.ciphers_action_change_name_title
    }.wrap()
    FlatItemAction(
        id = "cipher.changeName",
        leading = icon,
        title = title,
        onClick = onClick {
            before?.invoke()

            val items = ciphers
                .sortedWith(StringComparatorIgnoreCase { it.name })
                .map { cipher ->
                    ConfirmationRoute.Args.Item.StringItem(
                        key = cipher.id,
                        value = cipher.name,
                        title = cipher.name,
                        type = ConfirmationRoute.Args.Item.StringItem.Type.Text,
                        canBeEmpty = false,
                    )
                }
            val route = confirmationRouteFactory.registerRouteResultReceiver(
                args = ConfirmationRoute.Args(
                    icon = icon,
                    title = translate(title),
                    items = items,
                ),
            ) { result ->
                if (result is ConfirmationResult.Confirm) {
                    val cipherIdsToNames = result
                        .data
                        .mapValues { it.value as String }
                    changeCipherNameById
                        .withReads(cipherIdsToNames, reads = ciphers.associate { it.id to it.revision })
                        .launchIn(appScope)
                }

                val success = result is ConfirmationResult.Confirm
                after?.invoke(success)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

fun RememberStateFlowScope.cipherChangeTagsAction(
    changeCipherTagsById: ChangeCipherTagsById,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.AutoMirrored.Outlined.Label)
    val title = Res.string.ciphers_action_change_tags_title.wrap()
    FlatItemAction(
        id = "cipher.changeTags",
        leading = icon,
        title = title,
        onClick = onClick {
            before?.invoke()

            val initialTags = aggregateCipherTags(ciphers)
            val route = registerRouteResultReceiver(
                route = TagsConfirmationRoute(
                    args = TagsConfirmationRoute.Args(
                        initialTags = initialTags,
                    ),
                ),
            ) { result ->
                if (result is TagsConfirmationResult.Confirm) {
                    val cipherIdsToTags = ciphers
                        .associate { cipher ->
                            cipher.id to result.tags
                        }
                    changeCipherTagsById
                        .fromDialog(
                            cipherIdsToTags = cipherIdsToTags,
                            opened = initialTags,
                            reads = ciphers.associate { it.id to it.revision },
                        )
                        .launchIn(appScope)
                }

                val success = result is TagsConfirmationResult.Confirm
                after?.invoke(success)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

/** What the alerts dialog opened on [ciphers] shows: each switch on where any of them has it on. */
internal fun watchtowerAlertsShown(
    ciphers: List<DSecret>,
): Map<DWatchtowerAlertType, Boolean> = DWatchtowerAlertType.entries
    .filter { it.canBeDisabled }
    .associateWith { watchtowerAlert ->
        ciphers
            .any { cipher ->
                watchtowerAlert !in cipher.ignoredAlerts
            }
    }

/**
 * The request of the alerts dialog opened on [ciphers] with the switches [shown] and closed with
 * [checked], by the name of each alert type: every item gets every switch, and what the dialog
 * showed goes along, so that a native row gets only the switches its user flipped.
 */
internal fun watchtowerAlertsRequest(
    ciphers: List<DSecret>,
    shown: Map<DWatchtowerAlertType, Boolean>,
    checked: Map<String, Any?>,
): PatchWatchtowerAlertCipherRequest {
    val patch = DWatchtowerAlertType.entries
        .mapNotNull {
            val on = checked[it.name] as? Boolean
                ?: return@mapNotNull null
            it to !on
        }
        .toMap()
    return PatchWatchtowerAlertCipherRequest(
        patch = ciphers
            .associate { cipher ->
                cipher.id to patch
            },
        // What the dialog showed, in the terms of the patch.
        opened = shown.mapValues { (_, on) -> !on },
    )
}

internal fun aggregateCipherTags(
    ciphers: List<DSecret>,
): List<String> = ciphers
    .asSequence()
    .flatMap { cipher -> cipher.tags }
    .distinct()
    .toList()
    .sortedWith(StringComparatorIgnoreCase { it })

fun RememberStateFlowScope.cipherChangePasswordAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    changeCipherPasswordById: ChangeCipherPasswordById,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.Password)
    val title = kotlin.run {
        val hasPasswords = ciphers.any { !it.login?.password.isNullOrEmpty() }
        if (hasPasswords) {
            if (ciphers.size > 1) {
                Res.string.ciphers_action_change_passwords_title
            } else {
                Res.string.ciphers_action_change_password_title
            }
        } else {
            if (ciphers.size > 1) {
                Res.string.ciphers_action_add_passwords_title
            } else {
                Res.string.ciphers_action_add_password_title
            }
        }.wrap()
    }
    FlatItemAction(
        id = "cipher.changePassword",
        leading = icon,
        title = title,
        onClick = onClick {
            before?.invoke()

            val items = ciphers
                .filter { it.type == DSecret.Type.Login }
                .sortedWith(StringComparatorIgnoreCase { it.name })
                .map { cipher ->
                    ConfirmationRoute.Args.Item.StringItem(
                        key = cipher.id,
                        value = cipher.login?.password.orEmpty(),
                        title = cipher.name,
                        type = ConfirmationRoute.Args.Item.StringItem.Type.Password,
                        canBeEmpty = true, // so you can clear passwords
                    )
                }
            val route = confirmationRouteFactory.registerRouteResultReceiver(
                args = ConfirmationRoute.Args(
                    icon = icon,
                    title = translate(title),
                    message = translate(Res.string.generator_password_note, 16),
                    items = items,
                ),
            ) { result ->
                if (result is ConfirmationResult.Confirm) {
                    val cipherIdsToPasswords = result
                        .data
                        .mapValues { it.value as String }
                    changeCipherPasswordById
                        .withReads(cipherIdsToPasswords, reads = ciphers.associate { it.id to it.revision })
                        .launchIn(appScope)
                }

                val success = result is ConfirmationResult.Confirm
                after?.invoke(success)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
fun RememberStateFlowScope.cipherViewPasswordHistoryAction(
    cipher: DSecret,
    before: (() -> Unit)? = null,
) = kotlin.run {
    val title = Res.string.ciphers_action_view_password_history_title.wrap()
    FlatItemAction(
        id = "cipher.viewPasswordHistory",
        leading = {
            BadgedBox(
                badge = {
                    val count = cipher.passwordHistory.size
                    AnimatedTotalCounterBadge(
                        count = count,
                    )
                },
            ) {
                Icon(
                    imageVector = Icons.Outlined.History,
                    contentDescription = null,
                )
            }
        },
        title = title,
        trailing = {
            ChevronIcon()
        },
        onClick = {
            val intent = NavigationIntent.NavigateToRoute(
                VaultViewPasswordHistoryRoute(
                    itemId = cipher.id,
                ),
            )
            navigate(intent)
        },
    )
}

fun RememberStateFlowScope.cipherCreateEnvironmentMountAction(
    cipher: DSecret,
) = kotlin.run {
    FlatItemAction(
        id = "cipher.createEnvironmentMount",
        leading = icon(Icons.Outlined.Description),
        title = Res.string.environments_mount_create.wrap(),
        onClick = {
            val intent = NavigationIntent.NavigateToRoute(
                EnvironmentMountRoute(
                    environmentId = cipher.id,
                ),
            )
            navigate(intent)
        },
    )
}

fun RememberStateFlowScope.cipherViewSshAgentHistoryAction(
    cipher: DSecret,
) = kotlin.run {
    FlatItemAction(
        id = "cipher.viewSshAgentHistory",
        leading = icon(Icons.Outlined.History),
        title = Res.string.ciphers_action_view_ssh_agent_history_title.wrap(),
        trailing = {
            ChevronIcon()
        },
        onClick = {
            val intent = NavigationIntent.NavigateToRoute(
                SshAgentHistoryRoute(
                    cipherId = cipher.id,
                ),
            )
            navigate(intent)
        },
    )
}

/** The CLI, MCP and local `.env` file requests that reached an environment. */
fun RememberStateFlowScope.cipherViewCliAgentHistoryAction(
    cipher: DSecret,
) = kotlin.run {
    FlatItemAction(
        id = "cipher.viewCliAgentHistory",
        leading = icon(Icons.Outlined.History),
        title = Res.string.ciphers_action_view_request_log_title.wrap(),
        trailing = {
            ChevronIcon()
        },
        onClick = {
            val intent = NavigationIntent.NavigateToRoute(
                CliAgentHistoryRoute(
                    cipherId = cipher.id,
                ),
            )
            navigate(intent)
        },
    )
}

fun RememberStateFlowScope.cipherArchiveAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    archiveCipherById: ArchiveCipherById,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.Archive)
    val title = Res.string.ciphers_action_archive_title.wrap()
    FlatItemAction(
        id = "cipher.archive",
        leading = icon,
        title = title,
        onClick = onClick {
            before?.invoke()

            val route = confirmationRouteFactory.registerRouteResultReceiver(
                args = ConfirmationRoute.Args(
                    icon = icon(Icons.Outlined.Archive),
                    title = translate(Res.string.ciphers_action_archive_confirmation_title.wrap()),
                ),
            ) { result ->
                if (result is ConfirmationResult.Confirm) {
                    val cipherIds = ciphers
                        .map { it.id }
                        .toSet()
                    archiveCipherById(cipherIds)
                        .launchIn(appScope)
                }

                val success = result is ConfirmationResult.Confirm
                after?.invoke(success)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

fun RememberStateFlowScope.cipherUnarchiveAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    unarchiveCipherById: UnarchiveCipherById,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.Unarchive)
    val title = Res.string.ciphers_action_unarchive_title.wrap()
    FlatItemAction(
        id = "cipher.unarchive",
        leading = icon,
        title = title,
        onClick = onClick {
            before?.invoke()

            val route = confirmationRouteFactory.registerRouteResultReceiver(
                args = ConfirmationRoute.Args(
                    icon = icon(Icons.Outlined.Unarchive),
                    title = translate(Res.string.ciphers_action_unarchive_confirmation_title.wrap()),
                ),
            ) { result ->
                if (result is ConfirmationResult.Confirm) {
                    val cipherIds = ciphers
                        .map { it.id }
                        .toSet()
                    unarchiveCipherById(cipherIds)
                        .launchIn(appScope)
                }

                val success = result is ConfirmationResult.Confirm
                after?.invoke(success)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

/** Bitwarden deletes items that have been in the Trash for longer than this. */
private const val BITWARDEN_TRASH_AUTO_DELETE_DAYS = 30

fun RememberStateFlowScope.cipherTrashAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    trashCipherById: TrashCipherById,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.Delete)
    val title = Res.string.ciphers_action_trash_title.wrap()
    FlatItemAction(
        id = "cipher.trash",
        leading = icon,
        title = title,
        danger = true,
        onClick = onClick {
            before?.invoke()

            val route = confirmationRouteFactory.registerRouteResultReceiver(
                args = ConfirmationRoute.Args(
                    icon = icon(Icons.Outlined.Delete),
                    title = translate(Res.string.ciphers_action_trash_confirmation_title.wrap()),
                    message = translate(
                        Res.plurals.ciphers_action_trash_confirmation_text_plural,
                        BITWARDEN_TRASH_AUTO_DELETE_DAYS,
                        BITWARDEN_TRASH_AUTO_DELETE_DAYS,
                    ),
                ),
            ) { result ->
                if (result is ConfirmationResult.Confirm) {
                    val cipherIds = ciphers
                        .map { it.id }
                        .toSet()
                    trashCipherById(cipherIds)
                        .launchIn(appScope)
                }

                val success = result is ConfirmationResult.Confirm
                after?.invoke(success)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

fun RememberStateFlowScope.cipherRestoreAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    restoreCipherById: RestoreCipherById,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.RestoreFromTrash)
    val title = Res.string.ciphers_action_restore_title.wrap()
    FlatItemAction(
        id = "cipher.restore",
        leading = icon,
        title = title,
        onClick = onClick {
            before?.invoke()

            val route = confirmationRouteFactory.registerRouteResultReceiver(
                args = ConfirmationRoute.Args(
                    icon = icon(Icons.Outlined.RestoreFromTrash),
                    title = translate(Res.string.ciphers_action_restore_confirmation_title.wrap()),
                ),
            ) { result ->
                if (result is ConfirmationResult.Confirm) {
                    val cipherIds = ciphers
                        .map { it.id }
                        .toSet()
                    restoreCipherById(cipherIds)
                        .launchIn(appScope)
                }

                val success = result is ConfirmationResult.Confirm
                after?.invoke(success)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

fun RememberStateFlowScope.cipherDeleteAction(
    confirmationRouteFactory: ConfirmationRouteFactory,
    removeCipherById: RemoveCipherById,
    confirmAccessByPassword: ConfirmAccessByPasswordUseCase,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val icon = icon(Icons.Outlined.DeleteForever)
    val title = Res.string.ciphers_action_delete_title.wrap()
    FlatItemAction(
        id = "cipher.delete",
        leading = icon,
        title = title,
        danger = true,
        onClick = onClick {
            before?.invoke()

            val route = confirmationRouteFactory.registerRouteResultReceiver(
                args = ConfirmationRoute.Args(
                    icon = icon(Icons.Outlined.DeleteForever),
                    title = translate(Res.string.ciphers_action_delete_confirmation_title),
                ),
            ) { result ->
                if (result is ConfirmationResult.Confirm) {
                    // The revision of each row as the screen read it: a native
                    // account deletes for good only the rows the user saw.
                    val revisions = ciphers.associate { it.id to it.revision }
                    appScope.launch {
                        try {
                            removeCiphersForGood(
                                confirmationRouteFactory = confirmationRouteFactory,
                                removeCipherById = removeCipherById,
                                confirmAccessByPassword = confirmAccessByPassword,
                                revisions = revisions,
                            )
                        } catch (e: NativePurgeRefusedException) {
                            message(ToastMessage(type = ToastMessage.Type.ERROR, title = translate(e.title)))
                        }
                    }
                }

                val success = result is ConfirmationResult.Confirm
                after?.invoke(success)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}

/**
 * Deletes the items of [revisions], each by the revision of the row the screen read, for good.
 * A single native account can use its device approval. Across accounts one password
 * covers the selection. Native items go first, so that a password that does not
 * open them, or a row written since, deletes nothing either.
 */
private suspend fun RememberStateFlowScope.removeCiphersForGood(
    confirmationRouteFactory: ConfirmationRouteFactory,
    removeCipherById: RemoveCipherById,
    confirmAccessByPassword: ConfirmAccessByPasswordUseCase,
    revisions: Map<String, Long>,
) {
    val cipherIds = revisions.keys
    val native = removeCipherById.nativeOf(cipherIds).bind()
    if (native.isNotEmpty()) {
        val reads = revisions.filterKeys { it in native }
        val supported = removeCipherById.signedPurge
        val accountId = supported?.singleAccount(native)?.bind()
        if (accountId != null && supported.manager?.enabled(accountId) == true) {
            var passwordError: String? = null
            while (true) {
                val approval = requestNativeApproval(
                    accountId,
                    supported.manager,
                    confirmationRouteFactory,
                    translate(Res.string.ciphers_action_delete_title),
                    icon = icon(Icons.Outlined.DeleteForever),
                    action = NativeSigningAction.Purge(reads),
                    passwordError = passwordError,
                ) ?: return
                try {
                    supported.purgeApproved(reads, approval).bind()
                    break
                } catch (_: PasswordMismatchException) {
                    passwordError = translate(Res.string.error_incorrect_password)
                }
            }
        } else {
            val password = awaitKeyguardAuthorityPassword(
                confirmationRouteFactory = confirmationRouteFactory,
                confirmAccessByPassword = confirmAccessByPassword,
                title = Res.string.ciphers_action_delete_title,
                icon = icon(Icons.Outlined.DeleteForever),
            ) ?: return
            removeCipherById.purge(reads, password).bind()
        }
    }
    val others = cipherIds - native
    if (others.isNotEmpty()) {
        removeCipherById(others).bind()
    }
}

fun RememberStateFlowScope.cipherWatchtowerAlerts(
    confirmationRouteFactory: ConfirmationRouteFactory,
    patchWatchtowerAlertCipher: PatchWatchtowerAlertCipher,
    ciphers: List<DSecret>,
    before: (() -> Unit)? = null,
    after: ((Boolean) -> Unit)? = null,
) = kotlin.run {
    val totalUniqueIgnoredAlerts = ciphers
        .asSequence()
        .flatMap { cipher -> cipher.ignoredAlerts.keys }
        .toSet()
        .count()
    val title = Res.string.ciphers_action_configure_watchtower_alerts_title.wrap()
    FlatItemAction(
        id = "cipher.watchtowerAlerts",
        leading = {
            BadgedBox(
                badge = {
                    AnimatedTotalCounterBadge(
                        count = totalUniqueIgnoredAlerts,
                        predicate = { it > 0 },
                    )
                },
            ) {
                Icon(
                    imageVector = Icons.Outlined.EditNotifications,
                    contentDescription = null,
                )
            }
        },
        title = title,
        onClick = onClick {
            before?.invoke()

            val opened = watchtowerAlertsShown(ciphers)
            val items = opened
                .map { (watchtowerAlert, checked) ->
                    ConfirmationRoute.Args.Item.BooleanItem(
                        key = watchtowerAlert.name,
                        title = translate(watchtowerAlert.title),
                        value = checked,
                    )
                }

            val route = confirmationRouteFactory.registerRouteResultReceiver(
                args = ConfirmationRoute.Args(
                    icon = icon(Icons.Outlined.EditNotifications),
                    title = translate(title),
                    items = items,
                ),
            ) { result ->
                if (result is ConfirmationResult.Confirm) {
                    val request = watchtowerAlertsRequest(
                        ciphers = ciphers,
                        shown = opened,
                        checked = result.data,
                    )
                    patchWatchtowerAlertCipher(request)
                        .launchIn(appScope)
                }

                val success = result is ConfirmationResult.Confirm
                after?.invoke(success)
            }
            val intent = NavigationIntent.NavigateToRoute(route)
            navigate(intent)
        },
    )
}
