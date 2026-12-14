package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.session.BrowserExtensionSessionDependencies
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserRequestException
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSuite
import com.artemchep.keyguard.nativecrypto.NativeNoiseKeyPair
import kotlin.io.encoding.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The pairings of the extensions. Each one has a record outside of the vault,
 * which serves while the vault is locked, and a record in the vault, which
 * confirms it. While the vault is unlocked, a pairing counts only if both
 * records agree on its ID, key and origin: a process that writes the outside
 * record alone pairs nothing. App-scoped.
 */
internal class BrowserPairings(
    private val store: BrowserPairingStore,
    private val vaultAccess: BrowserVaultAccess,
    private val cryptoGenerator: CryptoGenerator,
) {
    private val mutex = Mutex()

    /** A null snapshot ends the session without reporting a revocation. */
    val stored: Flow<List<BrowserPairingRecord>?> = store.records

    /** Recovery rows can be removed, but never count as confirmation of a pairing. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val listed: Flow<List<BrowserPairing>> = combine(
        store.records,
        store.signingKeys.available,
        vaultAccess.unlocked.flatMapLatest { dependencies ->
            dependencies?.vaultPairings()?.identities ?: flowOf(null)
        },
    ) { records, available, confirmed ->
        records.orEmpty().mapNotNull { record ->
            val signing = record.identity.signing
            when {
                signing != BrowserSigningPin.Classical && !available ->
                    record.pairing.copy(recovery = BrowserPairing.Recovery.MISSING_KEY)
                signing is BrowserSigningPin.Pending -> record.pairing.copy(recovery = BrowserPairing.Recovery.PENDING)
                confirmed == null || confirmed.any(record.identity::samePairing) -> record.pairing
                confirmed.any(record.identity::matchesKey) ->
                    record.pairing.copy(recovery = BrowserPairing.Recovery.CONFLICT)
                else -> null
            }
        }
    }

    /** See [BrowserPairingStore.appKeyPair]. */
    suspend fun appKeyPair(): NativeNoiseKeyPair? = store.appKeyPair()

    val signingKeys get() = store.signingKeys

    /** See [BrowserPairingStore.find]. */
    suspend fun find(publicKey: ByteArray, origin: String, suite: BrowserSuite, pin: String? = null): BrowserPairing? =
        store.find(publicKey, origin, suite, pin)?.pairing

    /** See [BrowserPairingStore.touch]. */
    suspend fun touch(id: String) = store.touch(id)

    /**
     * An unreadable store cannot establish that a pairing was removed. An
     * unpaired answer for a pairing waits for a removal in progress, which
     * may yet put the vault's record back. An authorized run that upgraded
     * while locked reconciles the vault on its first unlocked check.
     */
    suspend fun confirmationError(
        id: String?,
        publicKey: ByteArray,
        origin: String,
        suite: BrowserSuite,
        pin: String? = null,
        authorized: Boolean = false,
    ): BrowserError? {
        val identity = id?.let { BrowserPairingIdentity.session(it, publicKey, origin, suite, pin) }
        val result = checkConfirmation(identity)
        val reconcile = authorized && result.olderMinimum
        val error = if (identity != null && (result.error == BrowserError.UNPAIRED || reconcile)) {
            mutex.withLock { checkConfirmation(identity, reconcile).error }
        } else {
            result.error
        }
        // Signed enrollment can raise the minimum while this session is checking the vault.
        return id?.let { store.minimumError(it, suite) } ?: error
    }

    /** Verifies the grant and applies the suite requirement before [issue] can authorize the run. */
    suspend fun <T> withConfirmedPairing(
        pairing: BrowserPairing?,
        publicKey: ByteArray,
        origin: String,
        suite: BrowserSuite,
        pin: String? = null,
        grantIsCurrent: () -> Boolean = { true },
        issue: (pairing: BrowserPairing, vaultConfirmed: Boolean) -> T,
    ): T = mutex.withLock {
        if (!grantIsCurrent()) throw BrowserRequestException(BrowserError.UNAUTHORIZED)
        val record = store.find(publicKey, origin, suite, pin)
        if (pairing == null || record == null || record.pairing.id != pairing.id) {
            throw BrowserRequestException(BrowserError.UNPAIRED)
        }
        val identity = BrowserPairingIdentity.session(pairing.id, publicKey, origin, suite, pin)
        val checked = checkConfirmation(identity)
        checked.error?.let { throw BrowserRequestException(it) }
        // Raise the outside minimum first so a lock or an interrupted vault write preserves it.
        val raising = record.identity.minimumSecurityGeneration < suite.generation
        if (raising) store.raiseMinimum(record.identity, suite)
        val confirmed = if (raising || checked.olderMinimum) checkConfirmation(identity, reconcile = true) else checked
        confirmed.error?.let { throw BrowserRequestException(it) }
        issue(pairing, confirmed.vaultConfirmed)
    }

    private data class Confirmation(
        val error: BrowserError? = null,
        val vaultConfirmed: Boolean = false,
        val olderMinimum: Boolean = false,
    )

    /** Only a fresh comparison can migrate a pairing to a signed identity. */
    private suspend fun checkConfirmation(
        identity: BrowserPairingIdentity?,
        reconcile: Boolean = false,
    ): Confirmation {
        val vault = vaultAccess.dependencies()?.vaultPairings()
            ?: return Confirmation(BrowserError.UNPAIRED.takeIf { identity == null })
        return runCatchingUnlessCancelled {
            val records = vault.records()
                ?: return@runCatchingUnlessCancelled Confirmation(BrowserError.UPDATE_REQUIRED)
            val found = identity?.let { records.firstOrNull(it::samePeer) }
                ?: return@runCatchingUnlessCancelled Confirmation(BrowserError.UNPAIRED)
            found.confirmationError(identity)?.let { return@runCatchingUnlessCancelled Confirmation(it) }
            when {
                found.minimumSecurityGeneration == identity.minimumSecurityGeneration ->
                    Confirmation(vaultConfirmed = true)
                !reconcile -> Confirmation(vaultConfirmed = true, olderMinimum = true)
                else -> {
                    check(vault.update { current ->
                        check(found in current)
                        current.map { if (it == found) identity else it }
                    })
                    Confirmation(vaultConfirmed = true)
                }
            }
        }.getOrElse { Confirmation(BrowserError.NOT_ALLOWED) }
    }

    /** Bind the approval to the vault session and records the user was shown. */
    suspend fun prepareEnrollment(publicKey: ByteArray, origin: String): BrowserEnrollment = mutex.withLock {
        val vault = vaultAccess.currentVault() ?: throw BrowserRequestException(BrowserError.VAULT_LOCKED)
        val records = store.requireRecords()
        val key = Base64.encode(publicKey)
        val outside = records.singleOrNull { it.identity.matchesKey(key, origin) }
        val inside = vault.dependencies.vaultPairings().records()
            ?: throw BrowserRequestException(BrowserError.UPDATE_REQUIRED)
        BrowserEnrollment(vault, outside, inside.singleOrNull { it.matchesKey(key, origin) })
    }

    /**
     * Pairs the extension with [publicKey] at [origin], named [name], replacing
     * its earlier pairing there. Signed enrollment checks the prompt's snapshot
     * and persists a pending record first. Older suites write the vault first.
     * [onStored] issues the first run token before the pairing can be removed.
     *
     * @throws BrowserRequestException as [writeVaultFirst] does.
     */
    suspend fun <T : Any> add(
        decision: BrowserPairingDecision,
        publicKey: ByteArray,
        origin: String,
        suite: BrowserSuite,
        pin: String? = null,
        onStored: (BrowserPairing) -> T,
    ): T {
        val identity = BrowserPairingIdentity.session(cryptoGenerator.uuid(), publicKey, origin, suite, pin)
        if (suite.identity.requiresSigningPin) return mutex.withLock {
            val approval = checkNotNull(decision.enrollment)
            onStored(approval.commit(store, vaultAccess, identity, decision.name))
        }
        val name = decision.name
        return writeVaultFirst(
            // The earlier pairing of the extension there is replaced.
            transform = { records ->
                val previous = records.find { it.matchesKey(identity) }
                check(previous == null || previous.permits(suite))
                records.filterNot { it == previous } + identity
            },
            write = {
                val stored = runCatchingUnlessCancelled { store.add(identity, name) }
                stored.getOrNull()?.let(onStored)
            },
        )
    }

    /**
     * Forgets the pairing [id]. Removes the record in the vault first, then
     * the one outside of it: an outside record written back later pairs
     * nothing once the vault unlocks. A failed write may still reach the
     * disk, so it fails the removal only if the outside record is still there
     * or can't be read.
     *
     * @throws BrowserRequestException as [writeVaultFirst] does.
     */
    suspend fun remove(id: String) {
        writeVaultFirst(
            transform = { records -> records.filterNot { it.id == id } },
            write = {
                val forgotten = runCatchingUnlessCancelled { store.remove(id) }.isSuccess ||
                    runCatchingUnlessCancelled { store.readRecords() }.getOrNull()
                        ?.none { it.pairing.id == id } == true
                Unit.takeIf { forgotten }
            },
        )
    }

    /**
     * Writes the vault's records, [transform]ed and without those that have
     * no record outside of the vault, then the outside one with [write]. If
     * [write] returns `null`, puts the vault's records back: the vault
     * confirms no pairing that isn't stored, and the user can try again.
     *
     * @throws BrowserRequestException `vault_locked` while the vault is locked;
     *   `update_required` while the outside records are of a newer schema;
     *   `not_allowed` when a record can't be read or written.
     */
    private suspend fun <T : Any> writeVaultFirst(
        transform: (List<BrowserPairingIdentity>) -> List<BrowserPairingIdentity>,
        write: suspend () -> T?,
    ): T = mutex.withLock {
        val vault = vaultAccess.dependencies()?.vaultPairings()
            ?: throw BrowserRequestException(BrowserError.VAULT_LOCKED)
        val outside = store.requireRecords()
        var previous: List<BrowserPairingIdentity> = emptyList()
        val written = runCatchingUnlessCancelled {
            vault.update { records ->
                previous = records
                transform(records.pruned(outside))
            }
        }.getOrDefault(false)
        if (!written) throw BrowserRequestException(BrowserError.NOT_ALLOWED)
        write() ?: run {
            withContext(NonCancellable) {
                runCatchingUnlessCancelled { vault.update { previous } }
            }
            throw BrowserRequestException(BrowserError.NOT_ALLOWED)
        }
    }

    /** Names the pairing [id] [name]; the vault's record has no name. */
    suspend fun rename(id: String, name: String) {
        store.rename(id, name)
    }
}

internal class BrowserEnrollment(
    val vault: BrowserVault,
    val outside: BrowserPairingRecord?,
    val inside: BrowserPairingIdentity?,
) {
    /** Called under the pairing mutex. Incomplete writes leave only a pending minimum. */
    suspend fun commit(
        store: BrowserPairingStore,
        vaultAccess: BrowserVaultAccess,
        candidate: BrowserPairingIdentity,
        name: String,
    ): BrowserPairing {
        val vaultStore = vault.dependencies.vaultPairings()
        val records = store.requireRecords()
        if (!vaultAccess.isCurrent(vault.key)) throw BrowserRequestException(BrowserError.VAULT_LOCKED)
        verifySnapshot(candidate, vaultStore.records(), records, vaultAccess)
        val signing = candidate.signing
        check(signing is BrowserSigningPin.Verified)
        val prior = outside?.identity
        if (prior != null && !prior.acceptsEnrollment(inside, signing.digest)) {
            throw BrowserRequestException(BrowserError.SECURITY)
        }
        // With no outside record a fresh comparison replaces an orphan, as in legacy pairing.
        val identity = if (prior == null) candidate else candidate.copy(id = prior.id)
        val pending = identity.copy(signing = BrowserSigningPin.Pending(signing.digest))
        checkNotNull(store.add(pending, name))
        check(vaultStore.update { current ->
            check(current.singleOrNull { it.matchesKey(candidate) } == inside)
            current.pruned(records).filterNot { it.matchesKey(candidate) } + identity
        })
        check(vaultAccess.isCurrent(vault.key))
        val stored = checkNotNull(store.add(identity, name))
        check(vaultAccess.isCurrent(vault.key))
        return stored
    }

    private fun verifySnapshot(
        candidate: BrowserPairingIdentity,
        current: List<BrowserPairingIdentity>?,
        records: List<BrowserPairingRecord>,
        vaultAccess: BrowserVaultAccess,
    ) {
        if (current == null) throw BrowserRequestException(BrowserError.UPDATE_REQUIRED)
        val record = records.singleOrNull { it.identity.matchesKey(candidate) }
        if (record?.identity != outside?.identity ||
            current.singleOrNull { it.matchesKey(candidate) } != inside ||
            !vaultAccess.isCurrent(vault.key)
        ) throw BrowserRequestException(BrowserError.NOT_ALLOWED)
    }
}

internal class BrowserPairingDecision(val name: String, val enrollment: BrowserEnrollment?)

/** Without the records that have no record outside of the vault. */
private fun List<BrowserPairingIdentity>.pruned(outside: List<BrowserPairingRecord>) =
    filter { record -> outside.any { it.identity.samePeer(record) } }

private fun BrowserExtensionSessionDependencies.vaultPairings() = BrowserVaultPairingStore(vaultSettings)
