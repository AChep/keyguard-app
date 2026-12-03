package com.artemchep.keyguard.common.service.attachment.offline.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AttachmentsOfflineAll
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineEntity
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineKeptBy
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineRepository
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFetcher
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentFileStore
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentNetworkGate
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentReconciler
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentService
import com.artemchep.keyguard.common.service.attachment.offline.findOfflineAttachment
import com.artemchep.keyguard.common.service.attachment.offline.hasCurrentCopy
import com.artemchep.keyguard.common.service.attachment.offline.offlineAttachments
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postFailure
import com.artemchep.keyguard.common.usecase.GetAttachmentsOfflinePolicy
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenCipherRepository
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class OfflineAttachmentReconcilerImpl(
    private val repository: AttachmentOfflineRepository,
    private val cipherRepository: BitwardenCipherRepository,
    private val tokenRepository: ServiceTokenRepository,
    private val fileStore: OfflineAttachmentFileStore,
    private val fetcher: OfflineAttachmentFetcher,
    private val service: OfflineAttachmentService,
    private val getAttachmentsOfflinePolicy: GetAttachmentsOfflinePolicy,
    private val networkGate: OfflineAttachmentNetworkGate,
    private val logRepository: LogRepository,
) : OfflineAttachmentReconciler {
    companion object {
        private const val TAG = "OfflineAttachmentReconciler"
    }

    private val mutex = Mutex()

    /**
     * What the last launched run applied in full, or `null` while a run
     * is on its way or after one failed. The app launches the reconciler
     * each time it starts, and values that were already applied in this
     * session need no other run.
     */
    private val reconciled = atomic<LaunchedRun?>(null)

    private data class LaunchedRun(
        val policy: AttachmentsOfflineAll,
        /** The copies of the setting may download. */
        val allowsRuleFetches: Boolean,
    )

    override fun launch(
        scope: CoroutineScope,
    ): Job = scope.launch {
        combine(
            getAttachmentsOfflinePolicy(),
            networkGate.allowsRuleFetches,
            ::LaunchedRun,
        )
            // The values that arrive during a run collapse to the latest one.
            .conflate()
            .collect { run ->
                val last = reconciled.value
                // A gate that closes needs no run: the fetches of the
                // setting stop by themselves. The gate that opens
                // again needs one, to start them.
                val gateOpened = run.allowsRuleFetches && last?.allowsRuleFetches != true
                if (last?.policy == run.policy && !gateOpened) {
                    reconciled.value = run
                    return@collect
                }
                // A run that fails or is cancelled may have changed some
                // pins, so the old value no longer holds.
                reconciled.value = null
                // The run applies these values, not the ones it would read
                // later: the guard must record what was applied.
                val applied = runReconcile(
                    accountId = null,
                    resetAttempts = false,
                    policy = run.policy,
                    allowsRuleFetches = run.allowsRuleFetches,
                )
                if (applied) {
                    reconciled.value = run
                }
            }
    }

    override fun reconcile(
        accountId: String?,
        resetAttempts: Boolean,
    ): IO<Unit> = ioEffect {
        runReconcile(
            accountId = accountId,
            resetAttempts = resetAttempts,
            policy = null,
            allowsRuleFetches = null,
        )
    }

    override fun purge(
        accountId: String,
    ): IO<Unit> = ioEffect {
        runCatchingUnlessCancelled { fileStore.purge(accountId) }
            .onFailure { e -> logFailure("Failed to delete the offline attachments of an account", e) }
    }

    /**
     * Runs one reconcile at a time. The [policy] is the setting to
     * apply, and [allowsRuleFetches] the network gate, or `null` to
     * read them.
     *
     * Returns `true` if the run finished and applied the setting in full.
     */
    private suspend fun runReconcile(
        accountId: String?,
        resetAttempts: Boolean,
        policy: AttachmentsOfflineAll?,
        allowsRuleFetches: Boolean?,
    ): Boolean = mutex.withLock {
        runCatchingUnlessCancelled { reconcileNow(accountId, resetAttempts, policy, allowsRuleFetches) }
            .onFailure { e -> logFailure("Failed to reconcile offline attachments", e) }
            .getOrDefault(false)
    }

    /**
     * Returns `true` if the setting was applied in full.
     */
    private suspend fun reconcileNow(
        accountId: String?,
        resetAttempts: Boolean,
        policy: AttachmentsOfflineAll?,
        allowsRuleFetches: Boolean?,
    ): Boolean {
        // A full run lists the directories before the vault is read: a directory
        // is purged only if its account was already gone when the vault was read.
        // If the listing fails, the run cleans up no directory and purges nothing.
        val directoryAccountIds = accountId?.let { setOf(it) }
            ?: runCatchingUnlessCancelled { fileStore.accountIds() }
                .onFailure { e -> logFailure("Failed to list the offline attachment directories", e) }
                .getOrDefault(emptySet())
        val pins = getPins(accountId)
        // The setting goes first, so the loop and the sweep
        // see the pins it adds and removes.
        val offlineAll = runCatchingUnlessCancelled { reconcileOfflineAll(accountId, policy, pins) }
            .onFailure { e -> logFailure("Failed to apply the setting to keep every attachment offline", e) }
            .getOrNull()
        val currentPins = if (offlineAll == null || offlineAll.changed) getPins(accountId) else pins
        // If the step failed before it knew which attachments
        // the setting keeps, every pin follows the usual rules.
        val eligibleTags = offlineAll?.eligibleTags
        val ruleFetchesAllowed = allowsRuleFetches ?: networkGate.allowsRuleFetches.first()
        val keptPins = currentPins
            .filter { pin ->
                // The pins the setting failed to remove get no fetch:
                // it no longer keeps their attachments.
                val isKept = pin.keptBy != AttachmentOfflineKeptBy.RULE ||
                    eligibleTags == null ||
                    pin.tag in eligibleTags
                // Its other pins wait for a network it allows.
                val waitsForNetwork = pin.keptBy.followsNetworkGate && !ruleFetchesAllowed
                val mayFetch = isKept && !waitsForNetwork
                runCatchingUnlessCancelled {
                    reconcilePin(
                        pin = pin,
                        resetAttempts = resetAttempts,
                        mayFetch = mayFetch,
                        ciphersById = offlineAll?.ciphersById,
                    )
                }
                    .onFailure { e -> logFailure("Failed to reconcile an offline attachment", e) }
                    .getOrDefault(true)
            }
        directoryAccountIds.forEach { directoryAccountId ->
            runCatchingUnlessCancelled {
                // Read the table itself: the shared flow of accounts may replay an
                // old list, and purging the copies of a new account is not undone.
                val isAccountKnown = tokenRepository.getById(AccountId(directoryAccountId)).bind() != null
                if (isAccountKnown) {
                    val referencedFileIds = keptPins
                        .filter { it.accountId == directoryAccountId }
                        .mapNotNullTo(mutableSetOf()) { it.offlineCopy?.fileId }
                    fileStore.sweep(directoryAccountId, referencedFileIds)
                } else if (accountId == null) {
                    // The account is gone, or the vault was created anew
                    // and the keys of these copies went with it.
                    fileStore.purge(directoryAccountId)
                }
            }.onFailure { e -> logFailure("Failed to clean up offline attachments", e) }
        }
        return offlineAll?.applied == true
    }

    private class OfflineAllResult(
        /** Every step succeeded. */
        val applied: Boolean,
        /** The step pinned or unpinned attachments, so the pins it read are out of date. */
        val changed: Boolean,
        /** The synced attachments in scope the setting keeps offline. */
        val eligibleTags: Set<AttachmentOfflineEntity.Tag>,
        /** The items of the vault by id, if the step read them. */
        val ciphersById: Map<String, BitwardenCipher>?,
    )

    /**
     * Pins the attachments the setting to keep every attachment offline
     * keeps and that have no pin among the [pins]. Removes the other pins
     * the setting made: all of them if it is off, else the ones of the
     * attachments above the maximum size or gone. Reads the setting if
     * [policy] is `null`.
     */
    private suspend fun reconcileOfflineAll(
        accountId: String?,
        policy: AttachmentsOfflineAll?,
        pins: List<AttachmentOfflineEntity>,
    ): OfflineAllResult {
        val policy = policy ?: getAttachmentsOfflinePolicy().first()
        // A setting that is off keeps nothing, so it needs no items.
        val ciphers = if (policy.enabled) cipherRepository.getSnapshot().bind() else null
        val eligible = ciphers
            ?.let { getEligible(it, accountId, policy) }
            .orEmpty()
        val droppedTags = pins
            .filter { pin -> pin.keptBy == AttachmentOfflineKeptBy.RULE && pin.tag !in eligible }
            .map { it.tag }
        val unpinResult = runCatchingUnlessCancelled {
            if (droppedTags.isNotEmpty()) {
                service.unpinByRule(droppedTags).bind()
            }
        }.onFailure { e -> logFailure("Failed to remove the offline attachments of the setting", e) }
        // Only the attachments with no pin. The loop in reconcileNow
        // fetches the new pins, as any other pin with no copy.
        val newPins = eligible - pins.map { it.tag }.toSet()
        val pinResult = runCatchingUnlessCancelled {
            if (newPins.isNotEmpty()) {
                service.pinByRule(newPins).bind()
            }
        }.onFailure { e -> logFailure("Failed to pin the offline attachments of the setting", e) }
        return OfflineAllResult(
            applied = unpinResult.isSuccess && pinResult.isSuccess,
            changed = droppedTags.isNotEmpty() || newPins.isNotEmpty(),
            eligibleTags = eligible.keys,
            // With the deleted items: the loop removes their pins.
            ciphersById = ciphers?.associateBy { it.cipherId },
        )
    }

    /**
     * The synced attachments in scope the [policy] keeps offline, with
     * the account of the item of each.
     */
    private fun getEligible(
        ciphers: List<BitwardenCipher>,
        accountId: String?,
        policy: AttachmentsOfflineAll,
    ): Map<AttachmentOfflineEntity.Tag, String> = ciphers
        .asSequence()
        .filter { cipher -> accountId == null || cipher.accountId == accountId }
        // The items in the trash count, the deleted ones do not.
        .filterNot { cipher -> cipher.service.deleted }
        .flatMap { cipher ->
            cipher.offlineAttachments()
                .filter { attachment -> policy.covers(attachment.size) }
                .map { attachment ->
                    val tag = AttachmentOfflineEntity.Tag(
                        localCipherId = cipher.cipherId,
                        attachmentId = attachment.id,
                    )
                    tag to cipher.accountId
                }
        }
        .toMap()

    private suspend fun getPins(
        accountId: String?,
    ): List<AttachmentOfflineEntity> =
        (accountId?.let(repository::getByAccountId) ?: repository.getAll()).bind()

    /**
     * Unpins the attachment if it is gone, and starts the fetch of a missing
     * or out of date copy if [mayFetch]. Returns `true` if the pin stays.
     *
     * Looks the item up in [ciphersById], the items the run read, if any.
     * The pin goes only if a new read of its item agrees, so an item or
     * attachment added since keeps its pin.
     */
    private suspend fun reconcilePin(
        pin: AttachmentOfflineEntity,
        resetAttempts: Boolean,
        mayFetch: Boolean,
        ciphersById: Map<String, BitwardenCipher>?,
    ): Boolean {
        val attachment = ciphersById?.get(pin.localCipherId).findKeptAttachment(pin)
            ?: cipherRepository.getById(pin.localCipherId).bind().findKeptAttachment(pin)
        if (attachment == null) {
            service.unpin(pin.tag).bind()
            return false
        }
        // A pin with no fetch keeps its error too.
        if (mayFetch && !fileStore.hasCurrentCopy(pin, attachment)) {
            fetchIfRetryable(pin, resetAttempts)
        }
        return true
    }

    private suspend fun fetchIfRetryable(
        pin: AttachmentOfflineEntity,
        resetAttempts: Boolean,
    ) {
        val error = pin.error
        if (error != null && resetAttempts) {
            // A sync starts the count of attempts anew.
            repository.updateError(pin.tag, pin.pinId, null).bind()
        }
        if (error == null || resetAttempts || error.canRetry()) {
            fetcher.launch(pin.tag)
        }
    }

    private fun logFailure(
        message: String,
        failure: Throwable,
    ) = logRepository.postFailure(
        tag = TAG,
        message = message,
        failure = failure,
    )
}

/**
 * The synced attachment of the [pin], or `null` if it is gone.
 */
private fun BitwardenCipher?.findKeptAttachment(
    pin: AttachmentOfflineEntity,
): BitwardenCipher.Attachment.Remote? = this
    // An item in the trash keeps its copies, only
    // the permanent deletion removes them.
    ?.takeUnless { it.service.deleted }
    ?.findOfflineAttachment(pin.attachmentId)
