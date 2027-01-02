package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Save
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.common.service.crypto.GpgSshKey
import com.artemchep.keyguard.common.service.crypto.KeyPairGenerator
import com.artemchep.keyguard.common.service.environment.EnvironmentAccess
import com.artemchep.keyguard.common.service.environment.EnvironmentMounts
import com.artemchep.keyguard.common.service.environment.EnvironmentServiceException
import com.artemchep.keyguard.common.service.environment.ensureElevatedAccess
import com.artemchep.keyguard.common.usecase.CipherToolbox
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.auth.nativeaccount.review.NativeReviewRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.settings.component.cliPlatformClasses
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.LeAddRoute
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.util.cipherArchiveAction
import com.artemchep.keyguard.feature.home.vault.util.cipherChangeNameAction
import com.artemchep.keyguard.feature.home.vault.util.cipherChangePasswordAction
import com.artemchep.keyguard.feature.home.vault.util.cipherCopyToAction
import com.artemchep.keyguard.feature.home.vault.util.cipherCreateEnvironmentMountAction
import com.artemchep.keyguard.feature.home.vault.util.cipherCreateSshKeyFromGpgKeyAction
import com.artemchep.keyguard.feature.home.vault.util.cipherDeleteAction
import com.artemchep.keyguard.feature.home.vault.util.cipherDisableConfirmAccessAction
import com.artemchep.keyguard.feature.home.vault.util.cipherEnableConfirmAccessAction
import com.artemchep.keyguard.feature.home.vault.util.cipherExportAction
import com.artemchep.keyguard.feature.home.vault.util.cipherMoveToFolderAction
import com.artemchep.keyguard.feature.home.vault.util.cipherRestoreAction
import com.artemchep.keyguard.feature.home.vault.util.cipherSendAction
import com.artemchep.keyguard.feature.home.vault.util.cipherTrashAction
import com.artemchep.keyguard.feature.home.vault.util.cipherUnarchiveAction
import com.artemchep.keyguard.feature.home.vault.util.cipherViewCliAgentHistoryAction
import com.artemchep.keyguard.feature.home.vault.util.cipherViewPasswordHistoryAction
import com.artemchep.keyguard.feature.home.vault.util.cipherViewSshAgentHistoryAction
import com.artemchep.keyguard.feature.home.vault.util.cipherWatchtowerAlerts
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.sharing.ShareProfile
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.autofill
import com.artemchep.keyguard.res.copy_id
import com.artemchep.keyguard.res.native_conflicts_title
import com.artemchep.keyguard.res.passkey_save
import com.artemchep.keyguard.res.password_save
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.icons.KeyguardConflicts
import com.artemchep.keyguard.ui.icons.icon
import org.jetbrains.compose.resources.StringResource

/** Mutation, navigation and export commands shared by the header, menu and keyboard. */
internal class VaultDetailActions(
    private val access: VaultDetailAccess,
    private val mode: AppMode,
    private val toolbox: CipherToolbox,
    private val keys: VaultDetailKeys,
    private val gpgPublicKeyParser: GpgPublicKeyParser,
    private val keyPairGenerator: KeyPairGenerator,
    private val environmentAccess: EnvironmentAccess,
    private val environmentMounts: EnvironmentMounts,
    confirmationRouteFactory: ConfirmationRouteFactory,
) {
    private val binding = access.binding
    private val confirmations = binding.confirmations(confirmationRouteFactory)
    private val cipher = access.cipher
    private val ciphers = listOf(cipher)
    private val canTrash = cipher.deletedDate == null && cipher.service.remote != null

    val edit = if (access.canEdit) access.editAction() else null
    val delete = if (access.canDelete) {
        binding.cipherDeleteAction(
            confirmationRouteFactory = confirmations,
            removeCipherById = toolbox.removeCipherById,
            confirmAccessByPassword = toolbox.confirmAccessByPassword,
            ciphers = ciphers,
        )
    } else {
        null
    }
    val trash = if (access.canDelete && canTrash) {
        binding.cipherTrashAction(
            confirmationRouteFactory = confirmations,
            trashCipherById = toolbox.trashCipherById,
            ciphers = ciphers,
        )
    } else {
        null
    }

    /** Copies one of the authentication [keys] of the GPG key to a new SSH Key item. */
    fun createSshKey(keys: List<GpgSshKey>): FlatItemAction = binding
        .cipherCreateSshKeyFromGpgKeyAction(
            confirmationRouteFactory = confirmations,
            keyPairGenerator = keyPairGenerator,
            cipher = cipher,
            keys = keys,
        )
        .verify(access.verify)

    /** [gpgSshKeys] are the authentication keys that the user may copy, see [VaultDetailAccess.gpgSshKeys]. */
    fun header(
        icon: VaultItemIcon,
        gpgSshKeys: List<GpgSshKey>,
    ) = VaultViewState.Content.Cipher(
        version = binding.version,
        onShareWeb = if (cipher.deleted || cipher.archived || access.hidePasswords) {
            null
        } else {
            { scanner ->
                access.authorize {
                    val route = VaultShareRoute(scanner, ShareProfile.Web, cipher.id)
                    binding.navigate(NavigationIntent.NavigateToRoute(route))
                }
            }
        },
        elevatedAccessGranted = access.granted,
        data = cipher,
        icon = icon,
        synced = cipher.synced,
        onFavourite = if (access.canEdit) ::favourite else null,
        onEdit = edit,
        actions = menu(gpgSshKeys),
        primaryAction = primaryAction(),
        items = emptyList(),
    )

    private fun favourite(value: Boolean) {
        binding.runIfCurrent {
            toolbox.favouriteCipherById(setOf(cipher.id), value).launchIn(binding.appScope)
        }
    }

    private fun VaultDetailAccess.editAction(): () -> Unit {
        fun launchEditor() {
            val route = LeAddRoute(
                args = AddRoute.Args(
                    behavior = AddRoute.Args.Behavior(autoShowKeyboard = false, launchEditedCipher = false),
                    initialValue = cipher,
                ),
            )
            binding.navigate(NavigationIntent.NavigateToRoute(route))
        }
        return {
            if (cipher.type == DSecret.Type.Environment) {
                // The environment editor performs its own verification. Forward a current grant.
                binding.action {
                    if (cipher.reprompt && granted.value) {
                        try {
                            environmentAccess.ensureElevatedAccess(cipher.id) { binding.isCurrent() }
                        } catch (_: EnvironmentServiceException) {
                            // The editor will ask for access instead.
                        }
                    }
                    launchEditor()
                }
            } else {
                authorize(::launchEditor)
            }
        }
    }

    private fun primaryAction(): FlatItemAction? {
        if (mode is AppMode.HasType && mode.type != null && mode.type != cipher.type) return null
        return when (mode) {
            // A collection can allow filling a credential while hiding its password.
            // Keep the picker consistent with the list once membership is known.
            is AppMode.Pick -> if (!access.known) {
                null
            } else {
                FlatItemAction(
                    id = "cipher.primary.autofill",
                    title = Res.string.autofill.wrap(),
                    leading = icon(Icons.Outlined.AutoAwesome),
                    onClick = {
                        // Both Android pickers verify the selection when they deliver it.
                        binding.runIfCurrent { mode.onAutofill(cipher, AppMode.Pick.Extra()) }
                    },
                )
            }

            is AppMode.SavePasskey ->
                saveAction("cipher.primary.savePasskey", Res.string.passkey_save, mode.onComplete)

            is AppMode.SavePassword ->
                saveAction("cipher.primary.savePassword", Res.string.password_save, mode.onComplete)

            is AppMode.PickPasskey, is AppMode.Main, is AppMode.QuickSearch, is AppMode.Save -> null
        }
    }

    private fun saveAction(
        id: String,
        title: StringResource,
        onComplete: (DSecret) -> Unit,
    ): FlatItemAction? {
        if (!access.canEdit) return null
        return FlatItemAction(
            id = id,
            title = title.wrap(),
            leading = icon(Icons.Outlined.Save),
            onClick = { binding.runIfCurrent { onComplete(cipher) } },
        )
    }

    private fun menu(gpgSshKeys: List<GpgSshKey>): List<FlatItemAction> = buildList {
        addAccessActions()
        addHistoryActions()
        addEditActions()
        val createSshKey = gpgSshKeys
            .takeIf { it.isNotEmpty() }
            ?.let(::createSshKey)
        addAll(keys.menu(access, gpgPublicKeyParser, confirmations, createSshKey))
        // The remote ID is the same on every device.
        add(
            binding.copier().FlatItemAction(
                id = "cipher.copyId",
                title = Res.string.copy_id.wrap(),
                value = cipher.service.remote?.id ?: cipher.id,
                type = CopyText.Type.ID,
            ),
        )
        if (!access.hidePasswords) {
            add(binding.cipherExportAction(ciphers = ciphers).verify(access.verify))
        }
        addLifecycleActions()
    }.verify(binding::runIfCurrent)

    private fun MutableList<FlatItemAction>.addAccessActions() {
        if (access.account.type == AccountType.NATIVE && !access.hidePasswords) {
            add(
                FlatItemAction(
                    id = "cipher.native.conflicts",
                    icon = Icons.Outlined.KeyguardConflicts,
                    title = Res.string.native_conflicts_title.wrap(),
                    onClick = {
                        val route = NativeReviewRoute.Item(cipher.accountId, cipher.id, access.canEdit)
                        binding.navigate(NavigationIntent.NavigateToRoute(route))
                    },
                ).verify(access.verify),
            )
        }
        if (!access.canEdit) return
        if (cipher.reprompt) {
            add(
                binding.cipherDisableConfirmAccessAction(
                    rePromptCipherById = toolbox.rePromptCipherById,
                    ciphers = ciphers,
                ).verify(access.verify),
            )
        } else {
            add(
                binding.cipherEnableConfirmAccessAction(
                    rePromptCipherById = toolbox.rePromptCipherById,
                    ciphers = ciphers,
                ),
            )
        }
    }

    private fun MutableList<FlatItemAction>.addHistoryActions() {
        if (!access.hidePasswords && cipher.passwordHistory.isNotEmpty()) {
            add(binding.cipherViewPasswordHistoryAction(cipher).verify(access.verify))
        }
        if (cipher.type == DSecret.Type.SshKey) {
            add(binding.cipherViewSshAgentHistoryAction(cipher).verify(access.verify))
        }
        if (cipher.type == DSecret.Type.Environment) {
            if (cliPlatformClasses.any { it.isInstance(CurrentPlatform) }) {
                add(binding.cipherViewCliAgentHistoryAction(cipher).verify(access.verify))
            }
            // The native macOS environment editor creates local .env files.
            if (environmentMounts.state.value.supported && CurrentPlatform !is Platform.Desktop.MacOS.Native) {
                add(binding.cipherCreateEnvironmentMountAction(cipher))
            }
        }
    }

    private fun MutableList<FlatItemAction>.addEditActions() {
        if (access.canEdit) {
            add(
                binding.cipherChangeNameAction(
                    confirmationRouteFactory = confirmations,
                    changeCipherNameById = toolbox.changeCipherNameById,
                    ciphers = ciphers,
                ),
            )
            if (cipher.login != null) {
                add(
                    binding.cipherChangePasswordAction(
                        confirmationRouteFactory = confirmations,
                        changeCipherPasswordById = toolbox.changeCipherPasswordById,
                        ciphers = ciphers,
                    ).verify(access.verify),
                )
            }
        }
        if (access.canAdd && !access.hidePasswords) {
            add(
                binding.cipherSendAction(
                    confirmationRouteFactory = confirmations,
                    ciphers = ciphers,
                ).verify(access.verify),
            )
            add(
                binding.cipherCopyToAction(
                    isCurrent = binding::isCurrent,
                    copyCipherById = toolbox.copyCipherById,
                    ciphers = ciphers,
                ).verify(access.verify),
            )
        }
        if (access.canEdit) {
            add(
                binding.cipherMoveToFolderAction(
                    isCurrent = binding::isCurrent,
                    moveCipherToFolderById = toolbox.moveCipherToFolderById,
                    accountId = AccountId(cipher.accountId),
                    ciphers = ciphers,
                ),
            )
        }
        add(
            binding.cipherWatchtowerAlerts(
                confirmationRouteFactory = confirmations,
                patchWatchtowerAlertCipher = toolbox.patchWatchtowerAlertCipher,
                ciphers = ciphers,
            ),
        )
    }

    private fun MutableList<FlatItemAction>.addLifecycleActions() {
        if (access.canEdit) {
            if (cipher.archivedDate == null) {
                add(
                    binding.cipherArchiveAction(
                        confirmationRouteFactory = confirmations,
                        archiveCipherById = toolbox.archiveCipherById,
                        ciphers = ciphers,
                    ),
                )
            } else {
                add(
                    binding.cipherUnarchiveAction(
                        confirmationRouteFactory = confirmations,
                        unarchiveCipherById = toolbox.unarchiveCipherById,
                        ciphers = ciphers,
                    ),
                )
            }
        }
        if (!access.canDelete) return
        trash?.let(::add)
        if (cipher.deletedDate != null) {
            add(
                binding.cipherRestoreAction(
                    confirmationRouteFactory = confirmations,
                    restoreCipherById = toolbox.restoreCipherById,
                    ciphers = ciphers,
                ),
            )
        }
        if (!canTrash || cipher.hasError) delete?.let(::add)
    }
}
