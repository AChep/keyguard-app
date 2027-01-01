package com.artemchep.keyguard.feature.auth

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.PutProfileHiddenRequest
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.canSyncAccount
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.PutAccountColorById
import com.artemchep.keyguard.common.usecase.PutAccountMasterPasswordHintById
import com.artemchep.keyguard.common.usecase.PutAccountNameById
import com.artemchep.keyguard.common.usecase.PutProfileHidden
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.RemoveAccountById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRoute
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginRouteFactory
import com.artemchep.keyguard.feature.auth.bitwarden.sso.BitwardenSsoRoute
import com.artemchep.keyguard.feature.auth.certificate.AccountClientCertificateRoute
import com.artemchep.keyguard.feature.auth.keepass.access.KeePassAccessRoute
import com.artemchep.keyguard.feature.auth.keepass.repairKeePassAction
import com.artemchep.keyguard.feature.auth.nativeaccount.icon.NativeIconRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.imports.ImportRoute
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.sync.actionTitle
import com.artemchep.keyguard.feature.sync.isAvailable
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasBrowser
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.isCustom
import com.artemchep.keyguard.provider.bitwarden.usecase.RepairKeePassAccount
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_action_change_icon_title
import com.artemchep.keyguard.res.account_action_change_master_password_hint_title
import com.artemchep.keyguard.res.account_action_hide_success_off_title
import com.artemchep.keyguard.res.account_action_hide_success_on_title
import com.artemchep.keyguard.res.account_action_hide_text
import com.artemchep.keyguard.res.account_action_hide_title
import com.artemchep.keyguard.res.account_action_sign_out_title
import com.artemchep.keyguard.res.account_log_out_confirmation_text
import com.artemchep.keyguard.res.account_log_out_confirmation_title
import com.artemchep.keyguard.res.copy_id
import com.artemchep.keyguard.res.keepass_database_access
import com.artemchep.keyguard.res.master_password_hint
import com.artemchep.keyguard.res.sync
import com.artemchep.keyguard.res.sync_requested
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SwitchExpressive
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.SyncIcon
import com.artemchep.keyguard.ui.icons.icon

/** Commands share the account's lifetime across the toolbar, sync card and native menus. */
internal class AccountDetailActions(
    detail: AccountDetail,
    private val queueSyncById: QueueSyncById,
    private val removeAccountById: RemoveAccountById,
    private val putProfileHidden: PutProfileHidden,
    private val putAccountNameById: PutAccountNameById,
    private val putAccountMasterPasswordHintById: PutAccountMasterPasswordHintById,
    private val putAccountColorById: PutAccountColorById,
    private val bitwardenLoginRouteFactory: BitwardenLoginRouteFactory,
    private val onSignedIn: () -> Unit,
    private val repairKeePass: RepairKeePassAccount,
    confirmationRouteFactory: ConfirmationRouteFactory,
) {
    private val binding = detail.binding
    private val account = detail.account
    private val accountId = account.id
    private val token = detail.token
    val confirmations = binding.confirmations(confirmationRouteFactory)
    val openWebVault = binding.openWebVaultAction(account)
    val openLocalVault = account.localVaultUrl?.let { url ->
        { binding.navigate(NavigationIntent.NavigateToPreviewInFileManager(url)) }
    }

    fun editHint(hint: String?) = binding.accountTextEditAction(
        id = "account.masterPasswordHint.edit",
        title = Res.string.account_action_change_master_password_hint_title,
        label = Res.string.master_password_hint,
        value = hint.orEmpty(),
        confirmations = confirmations,
    ) { text -> putAccountMasterPasswordHintById(mapOf(accountId to text)) }

    private fun doReLogin(
        email: String,
        env: ServerEnv,
        sso: BitwardenToken.Sso?,
    ) {
        // Without a browser, an SSO account logs in
        // again with its master password.
        val loginRoute = if (sso != null && CurrentPlatform.hasBrowser()) {
            BitwardenSsoRoute(
                args = BitwardenSsoRoute.Args(
                    accountId = accountId.id,
                    env = env,
                    email = email,
                    organizationIdentifier = sso.organizationIdentifier,
                ),
            )
        } else {
            bitwardenLoginRouteFactory.create(
                args = BitwardenLoginRoute.Args(
                    accountId = accountId.id,
                    email = email,
                    emailEditable = false,
                    env = env,
                    envEditable = false,
                ),
            )
        }
        val route = registerRouteResultReceiver(loginRoute) { onSignedIn() }
        val intent = NavigationIntent.NavigateToRoute(route)
        binding.navigate(intent)
    }

    fun sync() = binding.runIfCurrent {
        queueSyncById(accountId)
            .effectTap {
                val title = binding.translate(Res.string.sync_requested)
                val msg = ToastMessage(
                    type = ToastMessage.Type.INFO,
                    title = title,
                )
                binding.message(msg)
            }
            .launchIn(binding.appScope)
    }

    private suspend fun signOut() {
        val intent = binding.createConfirmationDialogIntent(
            confirmationRouteFactory = confirmations,
            icon = icon(Icons.AutoMirrored.Outlined.Logout),
            title = binding.translate(Res.string.account_log_out_confirmation_title),
            message = binding.translate(Res.string.account_log_out_confirmation_text),
        ) {
            removeAccountById(setOf(accountId))
                .launchIn(binding.appScope)
        }
        binding.navigate(intent)
    }

    private fun setHidden(
        profileId: String,
        hidden: Boolean,
    ) = binding.runIfCurrent {
        val request = PutProfileHiddenRequest(
            patch = mapOf(
                profileId to hidden,
            ),
        )
        putProfileHidden(request)
            .effectTap {
                val title = if (hidden) {
                    binding.translate(Res.string.account_action_hide_success_on_title)
                } else {
                    binding.translate(Res.string.account_action_hide_success_off_title)
                }
                val msg = ToastMessage(
                    type = ToastMessage.Type.SUCCESS,
                    title = title,
                )
                binding.message(msg)
            }
            .launchIn(binding.appScope)
    }

    fun retry() = binding.runIfCurrent {
        queueSyncById(accountId).launchIn(binding.appScope)
    }

    private fun restoreAccess() {
        binding.navigate(NavigationIntent.NavigateToRoute(KeePassAccessRoute(accountId)))
    }

    suspend fun primaryAction(meta: DMeta?): AccountViewState.Content.Data.PrimaryAction? {
        val recovery = (meta?.lastSyncResult as? DMeta.LastSyncResult.Failure)
            ?.let { failure ->
                if (failure.cause == SyncFailureCause.UNTRUSTED_PROFILE && failure.recovery == SyncRecovery.REVIEW) {
                    SyncRecovery.SIGN_IN
                } else {
                    failure.recovery
                }
            }?.takeIf { it.isAvailable() } ?: return null
        return when (recovery) {
            // Generic failures already have an inline retry button.
            SyncRecovery.REVIEW, SyncRecovery.RETRY -> null

            SyncRecovery.REPLACE_CERTIFICATE -> (token as? BitwardenToken)
                ?.takeIf { it.env.back().isCustom() }
                ?.let {
                    AccountViewState.Content.Data.PrimaryAction(
                        text = binding.translate(recovery.actionTitle),
                        icon = Icons.Outlined.VerifiedUser,
                        onClick = {
                            binding.navigate(NavigationIntent.NavigateToRoute(AccountClientCertificateRoute(it.id)))
                        },
                    )
                }

            SyncRecovery.EDIT_WEBDAV, SyncRecovery.EDIT_S3,
            SyncRecovery.RECONNECT_DRIVE, SyncRecovery.UPDATE_DATABASE_CREDENTIALS,
            -> (token as? KeePassToken)?.let {
                binding.repairKeePassAction(recovery, it, repairKeePass, confirmations)
            }

            SyncRecovery.SIGN_IN -> (token as? BitwardenToken)?.let {
                AccountViewState.Content.Data.PrimaryAction(
                    text = binding.translate(recovery.actionTitle),
                    icon = Icons.AutoMirrored.Outlined.Login,
                    onClick = { doReLogin(it.user.email, it.env.back(), it.sso) },
                )
            }

            SyncRecovery.RESTORE_DATABASE_ACCESS -> AccountViewState.Content.Data.PrimaryAction(
                text = binding.translate(recovery.actionTitle),
                icon = Icons.Outlined.Folder,
                onClick = ::restoreAccess,
            )
        }
    }

    private val restoreAction = if (
        account.type == AccountType.KEEPASS && account.localVaultUrl?.startsWith("content://") == true &&
        SyncRecovery.RESTORE_DATABASE_ACCESS.isAvailable()
    ) {
        FlatItemAction(
            id = "account.databaseAccess",
            icon = Icons.Outlined.Folder,
            title = Res.string.keepass_database_access.wrap(),
            onClick = ::restoreAccess,
        )
    } else {
        null
    }

    private fun syncAction(
        status: AccountSyncRows,
        native: AccountNativeRows,
    ): FlatItemAction {
        val failure = status.meta?.lastSyncResult as? DMeta.LastSyncResult.Failure
        // A device that cannot sync from the native hero must not sync from the menu either.
        val syncing = status.syncing
        val allowed = canSyncAccount(syncing, failure?.recovery) &&
            (native.hero == null || native.hero.onSyncNow != null)
        return FlatItemAction(
            id = "account.sync",
            leading = { SyncIcon(rotating = syncing) },
            title = Res.string.sync.wrap(),
            onClick = if (allowed) ::sync else null,
        )
    }

    private fun hideAction(
        profileId: String,
        hidden: Boolean,
    ) = FlatItemAction(
        id = "account.hideProfile",
        selected = hidden,
        leading = { Icon(Icons.Outlined.VisibilityOff, null) },
        trailing = {
            SwitchExpressive(
                checked = hidden,
                onCheckedChange = { setHidden(profileId, it) },
            )
        },
        title = Res.string.account_action_hide_title.wrap(),
        text = Res.string.account_action_hide_text.wrap(),
        onClick = { setHidden(profileId, !hidden) },
    )

    suspend fun menu(
        profile: DProfile?,
        status: AccountSyncRows,
        native: AccountNativeRows,
    ): List<ContextItem> = buildContextItems {
        section {
            this += restoreAction
            this += syncAction(status, native)
            this += native.items.helpRecover
        }
        section {
            if (profile == null) return@section
            this += accountEditActions(
                scope = binding,
                profile = profile,
                confirmationRouteFactory = confirmations,
                putAccountNameById = putAccountNameById,
                putAccountColorById = putAccountColorById,
            )
            if (account.type == AccountType.NATIVE && native.items.canEditIcon) {
                this += FlatItemAction(
                    id = "account.icon.edit",
                    icon = Icons.Outlined.Image,
                    title = Res.string.account_action_change_icon_title.wrap(),
                    onClick = { binding.navigate(NavigationIntent.NavigateToRoute(NativeIconRoute(accountId))) },
                )
            }
        }
        section {
            if (CurrentPlatform.hasWatch()) return@section
            this += ImportRoute.actionOrNull(
                translator = binding,
                accountId = account.id,
                navigate = binding::navigate,
            )
        }
        // The profile ID is assigned on the first sync.
        if (profile != null) {
            section { this += hideAction(profile.profileId, profile.hidden) }
            section {
                this += binding.copier().FlatItemAction(
                    id = "account.copyId",
                    title = Res.string.copy_id.wrap(),
                    value = profile.profileId,
                    type = CopyText.Type.ID,
                )
            }
        }
        section {
            this += FlatItemAction(
                id = "account.signOut",
                icon = Icons.AutoMirrored.Outlined.Logout,
                title = Res.string.account_action_sign_out_title.wrap(),
                danger = true,
                onClick = if (status.syncing) null else binding.onClick { signOut() },
            )
        }
    }
}
