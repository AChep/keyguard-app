package com.artemchep.keyguard.feature.auth

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.emailleak.EmailLeakRoute
import com.artemchep.keyguard.feature.favicon.GravatarUrl
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasBrowser
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_action_email_verify_instructions_title
import com.artemchep.keyguard.res.account_action_premium_purchase_instructions_title
import com.artemchep.keyguard.res.account_action_tfa_title
import com.artemchep.keyguard.res.account_created_date
import com.artemchep.keyguard.res.account_premium_organization
import com.artemchep.keyguard.res.account_premium_personal
import com.artemchep.keyguard.res.bitwarden_premium
import com.artemchep.keyguard.res.bitwarden_unofficial_server
import com.artemchep.keyguard.res.copy
import com.artemchep.keyguard.res.database_version
import com.artemchep.keyguard.res.email
import com.artemchep.keyguard.res.email_not_verified
import com.artemchep.keyguard.res.email_verified
import com.artemchep.keyguard.res.master_password_hint
import com.artemchep.keyguard.res.pref_item_premium_status_active
import com.artemchep.keyguard.res.server_version
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.EmailIcon
import com.artemchep.keyguard.ui.icons.KeyguardPremium
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.runningFold

private const val UNVERIFIED_EMAIL_SCORE = 0.5f

/** Rows that depend on the profile, independently of sync, counters and storage. */
internal class AccountProfileRows(
    val profile: DProfile?,
    val name: VaultViewItem.Value?,
    val identity: List<VaultViewItem>,
    val description: VaultViewItem.Note?,
    val hint: VaultViewItem.Value?,
    val info: List<VaultViewItem>,
    val version: List<VaultViewItem>,
)

internal fun AccountDetail.profileRows(
    actions: AccountDetailActions,
    dateFormatter: DateFormatter,
): Flow<AccountProfileRows> = profiles.runningFold<DProfile?, AccountProfileRows?>(null) { previous, profile ->
    accountProfileRows(profile, previous, actions, dateFormatter)
}.filterNotNull()

private suspend fun AccountDetail.accountProfileRows(
    profile: DProfile?,
    previous: AccountProfileRows?,
    actions: AccountDetailActions,
    dateFormatter: DateFormatter,
): AccountProfileRows = with(binding) {
    val openWebVault = actions.openWebVault
    val copy = copier()
    val name = profile?.name?.takeIf { it.isNotBlank() }?.let { text ->
        previous?.name?.takeIf { it.value == text } ?: accountNameItem(this, text, copy)
    }
    // The binding fixes the email, avatar and hint. Only the two badges affect the identity rows.
    val identity = previous?.takeIf {
        it.profile?.emailVerified == profile?.emailVerified && it.profile?.twoFactorEnabled == profile?.twoFactorEnabled
    }?.identity ?: buildList {
        if (profile == null) return@buildList
        if (profile.email.isNotBlank()) add(emailItem(profile, avatar, openWebVault, copy))
        if (profile.twoFactorEnabled == false && CurrentPlatform.hasBrowser()) {
            add(
                VaultViewItem.InactiveTotp(
                    id = "inactive_tfa",
                    trailing = webVaultIcon(openWebVault),
                    onClick = openWebVault,
                ),
            )
        }
    }
    val description = profile?.description?.takeIf { it.isNotEmpty() }?.let {
        VaultViewItem.Note(id = "description", content = VaultViewItem.Note.Content.Text(it))
    }
    val hint = if (profile?.masterPasswordHintEnabled == true) {
        val text = profile.masterPasswordHint
        previous?.hint ?: masterPasswordHint(text, copy, actions.editHint(text))
    } else {
        null
    }
    val info = profileInfo(account.type, profile, openWebVault, dateFormatter)
    val version = versionRows(account.type, profile)
    AccountProfileRows(profile, name, identity, description, hint, info, version)
}

private suspend fun DetailBinding.profileInfo(
    type: AccountType,
    profile: DProfile?,
    openWebVault: (() -> Unit)?,
    dateFormatter: DateFormatter,
) = buildList<VaultViewItem> {
    if (profile == null || CurrentPlatform.hasWatch()) return@buildList
    premiumItem(openWebVault, profile)?.let { add(it) }
    if (type == AccountType.BITWARDEN && profile.creationDate != null) {
        val text = translate(Res.string.account_created_date, dateFormatter.formatDate(profile.creationDate))
        add(VaultViewItem.Label(id = "account.created", text = AnnotatedString(text)))
    }
}

private suspend fun DetailBinding.versionRows(
    type: AccountType,
    profile: DProfile?,
) = buildList<VaultViewItem> {
    if (profile?.unofficialServer == true) {
        val text = translate(Res.string.bitwarden_unofficial_server)
        add(VaultViewItem.Label(id = "unofficial_server", text = AnnotatedString(text)))
    }
    val versionRes = when (type) {
        AccountType.KEEPASS -> Res.string.database_version
        AccountType.BITWARDEN -> Res.string.server_version
        AccountType.NATIVE -> null
    }
    val version = profile?.serverVersion
    if (!version.isNullOrBlank() && versionRes != null) {
        val text = translate(versionRes, version)
        add(VaultViewItem.Label(id = AccountItemIds.VERSION_SERVER, text = AnnotatedString(text)))
    }
}

private suspend fun DetailBinding.emailBadges(profile: DProfile) = buildList {
    profile.emailVerified?.let { verified ->
        val label = if (verified) Res.string.email_verified else Res.string.email_not_verified
        val score = if (verified) 1f else UNVERIFIED_EMAIL_SCORE
        add(MutableStateFlow(VaultViewItem.Value.Badge(translate(label), score)))
    }
    if (profile.twoFactorEnabled == true) {
        add(MutableStateFlow(VaultViewItem.Value.Badge(translate(Res.string.account_action_tfa_title), 1f)))
    }
}

private suspend fun DetailBinding.emailItem(
    profile: DProfile,
    avatar: StateFlow<GravatarUrl?>?,
    onOpenWebVault: (() -> Unit)?,
    copyText: CopyText,
): VaultViewItem.Value {
    val email = profile.email
    return VaultViewItem.Value(
        id = AccountItemIds.EMAIL,
        title = translate(Res.string.email),
        value = email,
        avatar = avatar,
        leading = {
            EmailIcon(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape),
                gravatarUrl = avatar?.collectAsState()?.value,
            )
        },
        dropdown = buildContextItems {
            section {
                this += copyText.FlatItemAction(
                    id = "account.email.copy",
                    title = Res.string.copy.wrap(),
                    value = email,
                    type = CopyText.Type.EMAIL,
                )
            }
            section {
                this += LargeTypeRoute.showInLargeTypeActionOrNull(
                    translator = this@emailItem,
                    text = email,
                    navigate = this@emailItem::navigate,
                )
                this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
                    translator = this@emailItem,
                    text = email,
                    navigate = this@emailItem::navigate,
                )
            }
            if (profile.emailVerified == false && onOpenWebVault != null) {
                section {
                    this += FlatItemAction(
                        id = "account.email.verifyInstructions",
                        leading = icon(Icons.Outlined.VerifiedUser),
                        title = Res.string.account_action_email_verify_instructions_title.wrap(),
                        onClick = onOpenWebVault,
                    )
                }
            }
            section {
                this += EmailLeakRoute.checkBreachesEmailActionOrNull(
                    translator = this@emailItem,
                    accountId = AccountId(profile.accountId),
                    email = profile.email,
                    navigate = this@emailItem::navigate,
                )
            }
        },
        badge2 = emailBadges(profile),
    )
}

private fun webVaultIcon(onOpen: (() -> Unit)?) =
    if (onOpen != null) icon<RowScope>(Icons.AutoMirrored.Outlined.Launch) else null

private suspend fun DetailBinding.premiumItem(
    onOpenWebVault: (() -> Unit)?,
    profile: DProfile,
): VaultViewItem.Action? {
    if (profile.premium == null) return null

    val active = profile.premium || profile.premiumFromOrganization
    val description = when {
        !active -> Res.string.account_action_premium_purchase_instructions_title
        profile.unofficialServer -> null
        profile.premium -> Res.string.account_premium_personal
        else -> Res.string.account_premium_organization
    }
    return VaultViewItem.Action(
        id = "premium",
        title = translate(Res.string.bitwarden_premium),
        text = description?.let { translate(it) },
        leading = { Icon(Icons.Outlined.KeyguardPremium, null) },
        trailing = webVaultIcon(onOpenWebVault),
        badge = if (active) {
            VaultViewItem.Action.Badge(
                text = translate(Res.string.pref_item_premium_status_active),
                score = 1f,
            )
        } else {
            null
        },
        onClick = onOpenWebVault,
    )
}

private suspend fun DetailBinding.masterPasswordHint(
    hint: String?,
    copyText: CopyText,
    edit: FlatItemAction,
): VaultViewItem.Value = VaultViewItem.Value(
    id = "master_password_hint",
    title = translate(Res.string.master_password_hint),
    value = hint.orEmpty(),
    visibility = Visibility(
        concealed = true,
    ),
    leading = {
        Icon(Icons.AutoMirrored.Outlined.HelpOutline, null)
    },
    dropdown = buildContextItems {
        if (!hint.isNullOrBlank()) {
            section {
                this += copyText.FlatItemAction(
                    id = "account.masterPasswordHint.copy",
                    title = Res.string.copy.wrap(),
                    value = hint,
                )
            }
        }
        section {
            this += edit
        }
    },
)
