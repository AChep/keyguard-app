package com.artemchep.keyguard.feature.auth

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToOneOrNull
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.toIO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.model.firstOrNull
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.GetFingerprintByAccount
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.ServiceToken
import com.artemchep.keyguard.feature.crashlytics.crashlyticsTap
import com.artemchep.keyguard.feature.detail.DetailAvatars
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.detail.bindDetail
import com.artemchep.keyguard.feature.detail.detailLookup
import com.artemchep.keyguard.feature.favicon.GravatarUrl
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.bitwarden.mapper.labelRes
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.ui.autoclose.launchAutoPopSelfHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** Only changes to the open account's authority or concealed fields retire its actions. */
private data class AccountProfileAccess(
    val id: String,
    val email: String,
    val securityStamp: String?,
    val privateKey: String,
    val hintEnabled: Boolean,
    val hint: String?,
)

private fun DProfile.access() = AccountProfileAccess(
    profileId,
    email,
    securityStamp,
    privateKeyBase64,
    masterPasswordHintEnabled == true,
    masterPasswordHint,
)

private data class AccountSelection(
    val token: ServiceToken,
    val account: DAccount,
    val access: AccountProfileAccess?,
)

internal class AccountDetail(
    val binding: DetailBinding,
    val token: ServiceToken,
    val account: DAccount,
    val profiles: Flow<DProfile?>,
    val avatar: StateFlow<GravatarUrl?>?,
    val fingerprint: Flow<VaultViewItem.Value?>,
)

internal class AccountDetailSource(
    private val db: VaultDatabaseManager,
    private val getProfiles: GetProfiles,
    private val avatars: DetailAvatars,
    private val getFingerprint: GetFingerprintByAccount,
) {
    suspend fun open(
        screen: RememberStateFlowScope,
        accountId: AccountId,
    ): StateFlow<AccountDetail?> = with(screen) {
        // The single-account query supplies both the domain account and the provider commands.
        // A refreshed access token still belongs to the same verified login.
        val tokens = db.get().bind().accountQueries.getByAccountId(accountId.id).asFlow()
            .mapToOneOrNull(Dispatchers.IO)
            .map { row ->
                when (val token = row?.data_) {
                    is BitwardenToken -> token.copy(token = null)
                    else -> token
                }
            }.distinctUntilChanged()
            .map { token ->
                token?.let { it to it.toDomain { type -> translate(type.labelRes) } }
            }
        val profiles = getProfiles().map { it.firstOrNull(accountId) }.stateIn(screenScope)
        val selected = combine(tokens, profiles) { owner, profile ->
            owner?.let { (token, account) -> AccountSelection(token, account, profile?.access()) }
        }
        val current = bindDetail(selected) { selection ->
            if (selection == null) return@bindDetail null
            val access = selection.access
            val avatar = access?.email?.takeIf { it.isNotBlank() }?.let { email ->
                avatars.observe(liveScope, email)
            }
            val fingerprint = if (access == null || access.privateKey.isBlank()) {
                flowOf(null)
            } else {
                liveScope.detailLookup {
                    val phrase = getFingerprint(accountId).toIO().crashlyticsTap().attempt().bind().getOrNull()
                    phrase?.takeIf { it.isNotBlank() }?.let {
                        fingerprintPhraseItem("fingerprint", "account.fingerprint", it, copier())
                    }
                }
            }
            AccountDetail(
                binding = this,
                account = selection.account,
                token = selection.token,
                // A profile update can arrive before the binding observes the change of access.
                profiles = profiles.filter { it?.access() == access },
                avatar = avatar,
                fingerprint = fingerprint,
            )
        }
        launchAutoPopSelfHandler(current)
        current
    }
}
