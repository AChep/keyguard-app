package com.artemchep.keyguard.provider.nativeaccount.host

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStoreManager
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.keys.sameSigningKey
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRead
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeRemovals
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import kotlinx.coroutines.Dispatchers
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * What a host does with fresh approval: delete items for good, delete a collection, make a
 * collection, grant, change what a guest may do with a collection, rename a person, seal keys,
 * remove a device of their own, and the removals of the host: revoke a grant, remove a person, cut
 * a device, and report a device of their own lost in an account they host. The password is checked
 * by opening the person's signing seed, outside the lock, since Argon2id is slow; under the lock
 * [NativeHostSigner] signs for the state as it is then. The seed is wiped on every way out.
 *
 * Every command runs inside the operation of the vault's [sessions] that may take a statement
 * ([NativeSessions.takingRemovals]): a removal closes the sessions with what it shut out in its
 * transaction, and returns once their writers are over. So there is no way to make these
 * commands without the sessions.
 */
@Suppress("TooManyFunctions") // One function for each command, and the preview and signing they share.
class NativeHostStatements(
    private val db: VaultDatabaseManager,
    crypto: NativeAccountCrypto,
    private val wrapping: NativeKeyWrapping,
    private val clock: Clock,
    private val blobs: NativeBlobStore,
    private val sessions: NativeSessions,
    val approvals: NativeApprovalStoreManager? = null,
) {
    companion object {
        private const val TAG = "NativeHost"
    }

    private val signer = NativeHostSigner(crypto, sessions.snapshots)

    /**
     * Deletes the items the user saw, [reads], of the account [accountId] for good: the host's
     * `purge`. A row of [withoutRevision] is one whose caller holds no revision: only that it
     * is there is checked. See [NativeHostSigner.purge].
     */
    fun purge(
        accountId: String,
        reads: List<NativeRead>,
        password: String,
        withoutRevision: Collection<String> = emptyList(),
    ): IO<NativeHostAnswer> = withSeed(accountId, password) { seed ->
        signWithSeed(accountId) { database, now, after ->
            signer.purge(database, accountId, reads, seed, now, withoutRevision, after)
        }.also { blobs.sweep(accountId) }
    }

    /**
     * What deleting [collection] of the account [accountId] for good would take away now: read
     * under the lock, with no password, for a screen to show before the host approves it. Its
     * mark is what [deleteCollection] takes. See [NativeHostSigner.previewDelete].
     */
    fun previewDelete(
        accountId: String,
        collection: Id,
    ): IO<NativeCollectionDeletePreviewAnswer> = ioEffect(Dispatchers.Default) {
        db.mutate(TAG) { database ->
            database.transactionWithResult { signer.previewDelete(database, accountId, collection) }
        }.bind()
    }

    /**
     * Deletes [collection] of the account [accountId] for good, as the host saw it in the preview
     * of [mark] ([previewDelete]); [NativeHostAnswer.PlanChanged] where it changed since. A device
     * approval must be of [NativeSigningAction.DeleteCollection] with the same collection and
     * mark. See [NativeHostSigner.deleteCollection].
     */
    fun deleteCollection(
        accountId: String,
        collection: Id,
        mark: NativeCollectionDeleteMark,
        approval: NativeApproval,
    ): IO<NativeHostAnswer> = ioEffect {
        val action = NativeSigningAction.DeleteCollection(collection, mark)
        approved(accountId, approval, action) { database, now, seed, after ->
            deleteCollection(database, accountId, collection, mark, seed, now, after)
        }.bind().also { blobs.sweep(accountId) }
    }

    /** The collections to give [guest] access to; without one, the guests to make a new collection for. */
    fun sharingOptions(
        accountId: String,
        guest: Id?,
    ): IO<NativeSharingOptions?> =
        sharingOptions(accountId, guest?.let(NativeSharingSubject::Guest) ?: NativeSharingSubject.NewCollection)

    /**
     * What access to [subject] may be given from, in the account [accountId]. Null where this
     * device may not give any, or where the guest is not active or the collection does not exist.
     */
    fun sharingOptions(
        accountId: String,
        subject: NativeSharingSubject,
    ): IO<NativeSharingOptions?> = db.mutate(TAG) { database ->
        database.transactionWithResult { signer.sharingOptions(database, accountId, subject) }
    }

    /** Signs every grant of [plan], or none where what the user reviewed has changed. */
    fun share(
        plan: NativeSharingPlan,
        approval: NativeApproval,
    ): IO<NativeHostAnswer> = ioEffect {
        val reviewed = plan.reviewed
        val current = db.mutate(TAG) { database ->
            database.transactionWithResult { signer.isCurrent(database, plan) }
        }.bind()
        if (!current) return@ioEffect NativeHostAnswer.PlanChanged
        approved(reviewed.accountId, approval, NativeSigningAction.Share(plan)) { database, now, seed, after ->
            share(database, reviewed.accountId, plan.name, reviewed.subject, plan.selected, seed, now, after, plan)
        }.bind()
    }

    /**
     * Makes a collection named [name] in the account [accountId]: the host's `create`, its first
     * key stored, and its name saved, in one transaction. See [NativeHostSigner.createCollection].
     */
    fun createCollection(
        accountId: String,
        name: String,
        password: String,
    ): IO<NativeHostAnswer> = withSeed(accountId, password) { seed ->
        signWithSeed(accountId) { database, now, after ->
            signer.createCollection(database, accountId, name, seed, now, after)
        }
    }

    /**
     * Grants [level] on [collection] to [to] in the account [accountId], and signs the `rekey`
     * statements the module asks for after it. See [NativeHostSigner.grant].
     */
    fun grant(
        accountId: String,
        collection: Id,
        to: Id,
        level: GrantLevel,
        password: String,
    ): IO<NativeHostAnswer> = withSeed(accountId, password) { seed ->
        signWithSeed(accountId) { database, now, after ->
            signer.grant(database, accountId, collection, to, level, seed, now, after)
        }
    }

    /** Renames [of], a person of the account [accountId], to [name]. See [NativeHostSigner.rename]. */
    fun rename(
        accountId: String,
        of: Id,
        name: String,
        password: String,
    ): IO<NativeHostAnswer> = withSeed(accountId, password) { seed ->
        signWithSeed(accountId) { database, now, after ->
            signer.rename(database, accountId, of, name, seed, now, after)
        }
    }

    internal fun vaultIcon(
        accountId: String,
        change: NativeSigningAction.VaultIcon,
        approval: NativeApproval,
    ): IO<NativeHostAnswer> = approved(accountId, approval, change) { database, now, seed, after ->
        vaultIcon(database, accountId, change, seed, now, after)
    }

    /** A rename from People is password-only. Recheck the reviewed name in the signing transaction. */
    internal fun rename(
        accountId: String,
        change: NativeSigningAction.Rename,
        approval: NativeApproval,
    ): IO<NativeHostAnswer> {
        if (approval !is NativeApproval.Password) return ioEffect { NativeHostAnswer.Refused(null) }
        return approved(accountId, approval, change) { database, now, seed, after ->
            rename(database, accountId, change.person, change.name, seed, now, after, change.previousNameId)
        }
    }

    /** Seals the keys the module asks for, in `rekey` statements. See [NativeHostSigner.rekey]. */
    fun rekey(
        accountId: String,
        password: String,
    ): IO<NativeHostAnswer> = withSeed(accountId, password) { seed ->
        signWithSeed(accountId) { database, now, after -> signer.rekey(database, accountId, seed, now, after) }
    }

    /**
     * `true` where this device of the account [accountId] should seal keys ([rekey]): asked with
     * no password, for the app to ask for one. See [NativeHostSigner.isRekeyNeeded].
     */
    fun isRekeyNeeded(accountId: String): IO<Boolean> = db.mutate(TAG) { database ->
        // Under the vault's lock, as every read of the protocol's tables.
        database.transactionWithResult { signer.isRekeyNeeded(database, accountId) }
    }

    fun previewUpgrade(
        accountId: String,
        target: ULong,
    ): IO<NativeUpgradePreview?> = db.mutate(TAG) { database ->
        database.transactionWithResult { signer.previewUpgrade(database, accountId, target) }
    }

    fun raiseMinimum(
        accountId: String,
        preview: NativeUpgradePreview,
        password: String,
    ): IO<NativeHostAnswer> = withSeed(accountId, password) { seed ->
        signWithSeed(accountId, preview.current) { database, now, after ->
            signer.raiseMinimum(database, accountId, preview, seed, now, after)
        }
    }

    /**
     * Runs [block], one of [signer]'s commands, under the lock, inside the operation that may take
     * a statement ([NativeSessions.takingRemovals]): the `after` it is handed runs in its
     * transaction where something was signed, and has the sessions and what listens told of the
     * state now ([NativeRemovals.statementsTaken]): a removal closes the sessions with the devices
     * it removed, and in a shareable account nothing made before the statement goes out after this
     * returns. Once it signed something, the account's sessions are told. The caller opens the
     * person's seed once and wipes it.
     */
    internal suspend fun signWithSeed(
        accountId: String,
        previousMinimum: ULong? = null,
        reviewed: NativeAccountToken? = null,
        block: NativeHostSigner.(Database, Instant, (NativeAccountStore) -> Unit) -> NativeHostAnswer,
    ): NativeHostAnswer {
        val now = clock.now()
        // Something signed and committed is told whether or not the caller is cancelled meanwhile.
        var signed = false
        try {
            return sessions.takingRemovals { removals ->
                db.mutate(TAG) { database ->
                    if (reviewed != null && !reviewed.sameSigningKey(database.nativeAccountToken(accountId))) {
                        return@mutate NativeHostAnswer.PlanChanged
                    }
                    // The store recorded the person of each new device as it took its `deviceAdd`.
                    signer.block(database, now) { store ->
                        removals.statementsTaken(database, store, now, previousMinimum)
                    }.also { signed = it is NativeHostAnswer.Signed && it.statements.isNotEmpty() }
                }.bind()
            }
        } finally {
            if (signed) sessions.changed(accountId)
        }
    }

    /**
     * Removes [device], one of the person's own devices of the account [accountId], this one or
     * another, with the report that it is [lost] or without: a `deviceRemove`. The app password
     * opens the person's seed outside the lock; under it the state is read again, the module's
     * writer signs, the statement is taken and the rows rebuilt, and the sessions with every
     * device this one no longer keeps a room with are closed before the transaction returns; it
     * returns once each writer to them it cancelled is over. A device that removed itself has
     * stopped: it keeps no room, so every session of the account closes. The seed is wiped on
     * every way out.
     */
    fun removeDevice(
        accountId: String,
        device: Id,
        lost: Boolean,
        password: String,
    ): IO<NativeHostAnswer> = withSeed(accountId, password) { seed ->
        removeDeviceWithSeed(accountId, device, lost, seed)
    }

    /** [removeDevice] with the person's [seed], opened by the caller outside the lock; the caller wipes it. */
    internal suspend fun removeDeviceWithSeed(
        accountId: String,
        device: Id,
        lost: Boolean,
        seed: ByteArray,
    ): NativeHostAnswer = signWithSeed(accountId) { database, now, after ->
        removeDevice(database, accountId, device, lost, seed, now, after)
    }

    /**
     * What a removal of [target] in the account [accountId] would be if this device signed it now:
     * read under the lock, with no password, for a screen to show before the host confirms. Its
     * mark is what [revoke], [removePerson] and [cutDevice] take ([reportLost] takes the one of
     * [previewLost]). See [NativeHostSigner.previewRemoval].
     */
    fun previewRemoval(
        accountId: String,
        target: RemovalTarget,
    ): IO<NativeRemovalPreviewAnswer> = ioEffect(Dispatchers.Default) {
        db.mutate(TAG) { database ->
            database.transactionWithResult { signer.previewRemoval(database, accountId, target) }
        }.bind()
    }

    /**
     * What reporting [device], one of the person's own devices of the account [accountId], lost
     * would sign now ([reportLost]): the `deviceCut` planned for the state as it will be once
     * the `deviceRemove` signed before it is taken, so that its mark is the one the command
     * makes whenever nothing else changed. Read under the lock, with no password. See
     * [NativeHostSigner.previewLost].
     */
    fun previewLost(
        accountId: String,
        device: Id,
    ): IO<NativeRemovalPreviewAnswer> = ioEffect(Dispatchers.Default) {
        db.mutate(TAG) { database ->
            database.transactionWithResult { signer.previewLost(database, accountId, device) }
        }.bind()
    }

    /** Revokes [grant] in the account [accountId], for the plan of [mark]: the host's `revoke`. See [remove]. */
    fun revoke(
        accountId: String,
        grant: Id,
        mark: NativeRemovalMark,
        password: String,
    ): IO<NativeHostAnswer> = remove(accountId, RemovalTarget.Revoke(grant), mark, password)

    /** Removes [person] from the account [accountId], for the plan of [mark]: a `personRemove`. See [remove]. */
    fun removePerson(
        accountId: String,
        person: Id,
        mark: NativeRemovalMark,
        password: String,
    ): IO<NativeHostAnswer> = remove(accountId, RemovalTarget.PersonRemove(person), mark, password)

    /**
     * Cuts [device], a guest's or one of the host's own, in the account [accountId], for the plan
     * of [mark]: the host's `deviceCut`. See [remove].
     */
    fun cutDevice(
        accountId: String,
        device: Id,
        mark: NativeRemovalMark,
        password: String,
    ): IO<NativeHostAnswer> = remove(accountId, RemovalTarget.DeviceCut(device), mark, password)

    /**
     * A removal of the host, [target], in the account [accountId], for the plan of [mark] that
     * the host saw ([previewRemoval]). The app password opens the person's seed outside the
     * lock; under it the plan is made again, and where its mark is not [mark] nothing is signed
     * ([NativeHostAnswer.PlanChanged]). Else the removal is signed and taken, its keys stored,
     * the `rekey` statements the module asks for signed after it, the rows rebuilt, and, last
     * in that transaction, the sessions closed as the state now says; it returns once each
     * writer to a device it shut out is over ([signWithSeed]). See [NativeHostSigner.remove].
     */
    fun remove(
        accountId: String,
        target: RemovalTarget,
        mark: NativeRemovalMark,
        password: String,
    ): IO<NativeHostAnswer> = withSeed(accountId, password) { seed ->
        signWithSeed(accountId) { database, now, after ->
            remove(database, accountId, target, mark, seed, now, after)
        }
    }

    /**
     * Reports [device], one of the person's own devices of the account [accountId], which they
     * host, lost: its `deviceRemove` with `lost`, the host's `deviceCut` of the plan of [mark]
     * ([previewLost]), and the `rekey` statements the module asks for after them, in one
     * transaction, all or none; it returns as [remove] does. See [NativeHostSigner.reportLost].
     */
    fun reportLost(
        accountId: String,
        device: Id,
        mark: NativeRemovalMark,
        password: String,
    ): IO<NativeHostAnswer> = withSeed(accountId, password) { seed ->
        signWithSeed(accountId) { database, now, after ->
            reportLost(database, accountId, device, mark, seed, now, after)
        }
    }

    /**
     * What [change] of a guest's access in the account [accountId] would sign now: read under
     * the lock, with no password, for a screen to show before the host approves it. Its mark is
     * what [changeAccess] takes. See [NativeHostSigner.previewAccess].
     */
    fun previewAccess(
        accountId: String,
        change: NativeAccessChange,
    ): IO<NativeAccessPreviewAnswer> = ioEffect(Dispatchers.Default) {
        db.mutate(TAG) { database ->
            database.transactionWithResult { signer.previewAccess(database, accountId, change) }
        }.bind()
    }

    /**
     * Gives a guest of the account [accountId] the access of [change] and no other, by every
     * statement that takes, all or none, for the preview of [mark] ([previewAccess]);
     * [NativeHostAnswer.PlanChanged] where they are not the statements the host saw. A device
     * approval must be of [NativeSigningAction.Access] with the same change and mark. It returns
     * as [remove] does: nothing more goes out to who lost the access. See
     * [NativeHostSigner.changeAccess].
     */
    fun changeAccess(
        accountId: String,
        change: NativeAccessChange,
        mark: NativeAccessMark,
        approval: NativeApproval,
    ): IO<NativeHostAnswer> =
        approved(accountId, approval, NativeSigningAction.Access(change, mark)) { database, now, seed, after ->
            changeAccess(database, accountId, change, mark, seed, now, after)
        }

    internal fun purgeApproved(
        accountId: String,
        reads: List<NativeRead>,
        approval: NativeApproval,
    ): IO<NativeHostAnswer> = ioEffect {
        approved(
            accountId,
            approval,
            NativeSigningAction.Purge(
                reads.associate {
                    it.id to it.revision
                },
            ),
        ) { database, now, seed, after ->
            purge(database, accountId, reads, seed, now, emptyList(), after)
        }.bind().also { blobs.sweep(accountId) }
    }

    internal fun removeDevice(
        accountId: String,
        device: Id,
        lost: Boolean,
        approval: NativeApproval,
    ) = approved(accountId, approval, NativeSigningAction.Device(device, lost)) { database, now, seed, after ->
        removeDevice(database, accountId, device, lost, seed, now, after)
    }

    internal fun remove(
        accountId: String,
        target: RemovalTarget,
        mark: NativeRemovalMark,
        approval: NativeApproval,
    ) = approved(accountId, approval, NativeSigningAction.Removal(target, mark)) { database, now, seed, after ->
        remove(database, accountId, target, mark, seed, now, after)
    }

    internal fun reportLost(
        accountId: String,
        device: Id,
        mark: NativeRemovalMark,
        approval: NativeApproval,
    ) = approved(accountId, approval, NativeSigningAction.Lost(device, mark)) { database, now, seed, after ->
        reportLost(database, accountId, device, mark, seed, now, after)
    }

    private fun approved(
        accountId: String,
        approval: NativeApproval,
        action: NativeSigningAction,
        block: NativeHostSigner.(Database, Instant, ByteArray, (NativeAccountStore) -> Unit) -> NativeHostAnswer,
    ): IO<NativeHostAnswer> = ioEffect(Dispatchers.Default) {
        val token = db.get().bind().nativeAccountToken(accountId) ?: return@ioEffect NativeHostAnswer.NoAccount
        if (token.pendingRewrap != null || token.repair.contains(NativeAccountToken.Secret.SigningSeed)) {
            return@ioEffect NativeHostAnswer.Refused(null)
        }
        val opened = approval.open(token, wrapping, action) ?: return@ioEffect when (approval) {
            is NativeApproval.Device -> NativeHostAnswer.PlanChanged
            is NativeApproval.Password -> NativeHostAnswer.WrongPassword
        }
        opened.use {
            signWithSeed(accountId, reviewed = token) { database, now, after ->
                block(database, now, it.secret, after)
            }
        }
    }

    private fun withSeed(
        accountId: String,
        password: String,
        block: suspend (ByteArray) -> NativeHostAnswer,
    ): IO<NativeHostAnswer> = ioEffect(Dispatchers.Default) {
        val token = db.get().bind().nativeAccountToken(accountId)
            ?: return@ioEffect NativeHostAnswer.NoAccount
        if (token.pendingRewrap != null ||
            NativeAccountToken.Secret.SigningSeed in token.repair
        ) {
            return@ioEffect NativeHostAnswer.Refused(null)
        }
        val opened = wrapping.openSigningSeed(token, password)
            ?: return@ioEffect NativeHostAnswer.WrongPassword
        opened.use { block(it.secret) }
    }
}
