package com.artemchep.keyguard.provider.nativeaccount.usecase

import com.artemchep.keyguard.common.exception.PasswordMismatchException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.AddNativeAccount
import com.artemchep.keyguard.common.usecase.AddNativeAccountParams
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppLinkThisDevice
import com.artemchep.keyguard.common.usecase.GetKeyguardNetworkSettings
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.premium
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.normalized
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddAccountUtils
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountFactory
import com.artemchep.keyguard.provider.nativeaccount.thisNativeDeviceLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlin.time.Clock

/**
 * Makes a new native account on this device, private or shareable as the params say.
 *
 * 1. the app password is checked first: a seed wrapped under a mistyped password is lost;
 * 2. outside the lock, the secrets are drawn, the signing seed and the kit's code wrapped, and
 *    the protocol module's writer makes the account's objects;
 * 3. under the lock, in one transaction, the `account` row, the protocol's state, and every
 *    row the app reads, by a rebuild.
 *
 * The account's relay is the one linked devices use on this device, if they name one; whether
 * it keeps changes for offline devices is the person's choice ([AddNativeAccountParams.relayStorage]). This
 * device's `deviceAdd` carries the name linked devices know it by, and its platform.
 *
 * Adding a second account needs premium, as for the other kinds.
 */
class AddNativeAccountImpl(
    private val getPurchased: GetPurchased,
    private val getAccounts: GetAccounts,
    private val confirmAccessByPassword: ConfirmAccessByPasswordUseCase,
    private val db: VaultDatabaseManager,
    private val factory: NativeAccountFactory,
    private val cleanup: NativeAccountCleanup,
    private val markBackupAsDirty: MarkBackupAsDirty,
    private val clock: Clock,
    /**
     * The network settings of linked devices: a new account meets its devices through the
     * relay they name, else through the relay Keyguard hosts.
     */
    private val getNetworkSettings: GetKeyguardNetworkSettings? = null,
    /** This device's name, as linked devices know it: what its `deviceAdd` calls it. */
    private val getAppLinkThisDevice: GetAppLinkThisDevice? = null,
) : AddNativeAccount {
    companion object {
        private const val TAG = "AddAccount.native"
    }

    override fun invoke(params: AddNativeAccountParams): IO<AccountId> = ioEffect(Dispatchers.Default) {
        val confirmed = confirmAccessByPassword(params.password).bind()
        if (!confirmed) throw PasswordMismatchException()
        // Finish what the removal of an account left, before an
        // account can be added again.
        cleanup.finish().bind()

        val network = getNetworkSettings
            ?.invoke(P2pGroupId.AppLink)
            ?.first()
            ?.normalized()
        val type = when (params.type) {
            NativeAccountToken.Type.Private -> AccountType.Private
            NativeAccountToken.Type.Shareable -> AccountType.Shareable
        }
        val device = thisNativeDeviceLabel(getAppLinkThisDevice)
        factory.draft(params.name, type, device.label, device.platform).use { draft ->
            val token = factory.token(draft, params.password).copy(
                relayUrl = network?.relayUrl,
                iceUrl = network?.iceUrl,
                relayStorage = params.relayStorage,
            )
            db.mutate(TAG) { database ->
                check(cleanup.isFinished(database, token.account)) {
                    "The removal of this account is not finished."
                }
                database.transaction {
                    factory.install(database, token, draft, clock.now())
                }
            }.bind()
            AccountId(token.id)
        }
    }
        // Require premium for adding more than
        // one account.
        .premium(
            getPurchased = getPurchased,
            predicate = AddAccountUtils.getPremiumAddAccountPredicateIo(
                getAccounts = getAccounts,
            ),
        )
        .effectTap {
            markBackupAsDirty()
                .bind()
        }
}
