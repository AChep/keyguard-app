package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.keyvalue.KeyValueStore
import com.artemchep.keyguard.common.service.logging.LogLevel
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserRequestException
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSuite
import com.artemchep.keyguard.nativecrypto.NativeCryptoNoise
import com.artemchep.keyguard.nativecrypto.NativeNoiseKeyPair
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * The app's static key pair and the paired extensions. They live outside of
 * the vault, in `Files.BROWSER_EXTENSION`, so that the extensions can learn
 * the vault's state and ask to unlock it while it is locked. Any process that
 * writes the user's files can add a pairing here: while the vault is
 * unlocked, [BrowserPairings] counts only the ones the vault confirms.
 *
 * Both the static private key and the browser signing seed live in plain JSON, like the extension's own
 * key in the browser's storage.
 *
 * An unrecognized format is read-only. Sessions report an update requirement
 * and settings show only the records this version can read.
 */
class BrowserPairingStore(
    private val store: KeyValueStore,
    private val json: Json,
    private val logRepository: LogRepository,
    private val clock: Clock = Clock.System,
) {
    private val mutex = Mutex()

    internal val signingKeys = BrowserSigningKeys(store, logRepository) {
        readRecords()?.all { it.identity.signing == BrowserSigningPin.Classical } == true
    }
    private val keyPreference = store.getString(KEY_APP_KEY, "")
    private val pairingsPreference = store.getString(KEY_PAIRINGS, "")

    /**
     * Blocks existing sessions below the new minimum before they observe [records]. Updated under the
     * write mutex and bounded by the stored pairings. New sessions always check [find].
     */
    @Volatile
    private var minimumById: Map<String, Int>? = null

    // Guarded by the mutex.
    private var keyPair: NativeNoiseKeyPair? = null

    // Guarded by the mutex. Logged once: every session asks for the key,
    // and the extension's host retries every few seconds.
    private var keyErrorLogged = false

    /** The paired extensions, oldest first, or `null` for an unrecognized format. */
    internal val records: Flow<List<BrowserPairingRecord>?> = pairingsPreference
        // Use the preference only for changes. It can substitute the default for a stored null.
        .map { _: Any? -> runCatchingUnlessCancelled { readRecords() }.getOrNull() }

    /**
     * The app's static key pair, created on first use; `null` while the
     * stored one is unreadable, which is logged once. A newer app may store
     * it otherwise, so it is never replaced.
     */
    suspend fun appKeyPair(): NativeNoiseKeyPair? = mutex.withLock {
        keyPair?.let { return@withLock it }
        val stored = keyPreference.first()
        val created = if (stored.isEmpty()) {
            NativeCryptoNoise.generateKeyPair().also { pair ->
                keyPreference.setAndCommit(Base64.encode(pair.privateKey)).bind()
            }
        } else {
            decodeOrNull(stored)
                ?.takeIf { it.size == KEY_SIZE }
                ?.let(NativeCryptoNoise::keyPairOf)
                ?: run {
                    if (!keyErrorLogged) {
                        keyErrorLogged = true
                        logRepository.post(TAG, "The stored app key is unreadable", LogLevel.ERROR)
                    }
                    return@withLock null
                }
        }
        keyPair = created
        created
    }

    internal suspend fun minimumError(id: String, suite: BrowserSuite): BrowserError? {
        val minima = minimumById ?: try {
            mutex.withLock {
                minimumById ?: requireRecords().minima().also { minimumById = it }
            }
        } catch (e: BrowserRequestException) {
            return e.code
        }
        val minimum = minima[id] ?: BrowserSuite.XX.generation
        return BrowserError.NOT_SUPPORTED.takeIf { minimum > suite.generation }
    }

    /**
     * The pairing of the extension whose static key is [publicKey], at
     * [origin]: a known key at another origin is not paired there.
     */
    internal suspend fun find(
        publicKey: ByteArray,
        origin: String,
        suite: BrowserSuite,
        pin: String? = null,
    ): BrowserPairingRecord? {
        val key = Base64.encode(publicKey)
        return requireRecords()
            .firstOrNull { it.identity.matchesKey(key, origin) }
            ?.takeIf { it.identity.canResume(suite, pin) }
    }

    /**
     * The valid pairings, or `null` for an unrecognized format. Fails with
     * `not_allowed` while the store can't be read, as after a failed write
     * that it couldn't reload from: the preference would read as empty, which
     * would unpair every extension and prune every record in the vault. Every
     * pairing read, including [records], goes through it.
     */
    internal suspend fun readRecords(): List<BrowserPairingRecord>? {
        val values = runCatchingUnlessCancelled { store.getAll().bind() }
            .getOrElse { throw BrowserRequestException(BrowserError.NOT_ALLOWED) }
        if (KEY_PAIRINGS !in values) return emptyList()
        val value = values[KEY_PAIRINGS] as? String
        return value?.let { BrowserPairingCodec.readOutside(json, it) }
    }

    internal suspend fun requireRecords(): List<BrowserPairingRecord> =
        readRecords() ?: throw BrowserRequestException(BrowserError.UPDATE_REQUIRED)

    /** Replace the pairing at this key and origin, preserving its name when migrating. */
    internal suspend fun add(identity: BrowserPairingIdentity, name: String): BrowserPairing? = mutex.withLock {
        val records = readRecords() ?: return@withLock null
        val previous = records.singleOrNull { it.identity.matchesKey(identity) }
        val minimum = identity.minimumSecurityGeneration
        if (previous != null && previous.identity.minimumSecurityGeneration > minimum) return@withLock null
        require(identity.profile.requiresSigningPin == (identity.signing != BrowserSigningPin.Classical))
        val retained = previous?.pairing?.takeIf { it.id == identity.id }
        val now = clock.nowMillis()
        val pairing = BrowserPairing(
            id = identity.id,
            name = retained?.name ?: name,
            origin = identity.origin,
            createdAt = retained?.createdAt ?: now,
            lastUsedAt = now,
        )
        val others = records.filterNot { it.identity.matchesKey(identity) }
        write(others + BrowserPairingRecord(pairing, identity))
        pairing
    }

    /** Only a run with the same verified identity can raise its minimum without enrollment. */
    internal suspend fun raiseMinimum(previous: BrowserPairingIdentity, suite: BrowserSuite) = mutex.withLock {
        require(previous.profile == suite.identity)
        require(BrowserSuite.storedProfiles.getValue(suite.generation) == suite.identity)
        require(previous.minimumSecurityGeneration < suite.generation)
        val records = requireRecords()
        val current = records.singleOrNull { it.identity == previous }
            ?: throw BrowserRequestException(BrowserError.UNPAIRED)
        val upgraded = current.copy(identity = previous.copy(minimumSecurityGeneration = suite.generation))
        write(records.map { if (it === current) upgraded else it })
    }

    /** Forgets the pairing [id]. */
    suspend fun remove(id: String) = mutex.withLock {
        val records = readRecords()
            ?: return@withLock
        val remaining = records.filterNot { it.identity.id == id }
        if (remaining.size == records.size) return@withLock
        write(remaining)
    }

    /** Names the pairing [id] [name]. */
    suspend fun rename(id: String, name: String) = mutex.withLock {
        val records = readRecords()
            ?: return@withLock
        if (records.none { it.identity.id == id }) return@withLock
        write(records.map { if (it.identity.id == id) it.copy(pairing = it.pairing.copy(name = name)) else it })
    }

    /** Notes that the pairing [id] connected, at most once an hour. */
    suspend fun touch(id: String) = mutex.withLock {
        val records = readRecords()
            ?: return@withLock
        val now = clock.nowMillis()
        val record = records.firstOrNull { it.identity.id == id }
            ?: return@withLock
        if (now - record.pairing.lastUsedAt < LAST_USED_INTERVAL) return@withLock
        write(records.map { if (it.identity.id == id) it.copy(pairing = it.pairing.copy(lastUsedAt = now)) else it })
    }

    private suspend fun write(records: List<BrowserPairingRecord>) {
        val value = BrowserPairingCodec.writeOutside(json, records)
        // A failed or cancelled commit may already have reached disk. Invalidate before writing
        // so the next check waits for this writer and reloads the published records on failure.
        minimumById = null
        pairingsPreference.setAndCommit(value).bind()
        minimumById = records.minima()
    }

    private companion object {
        const val TAG = "BrowserPairingStore"
        const val KEY_APP_KEY = "app_static_key"
        const val KEY_PAIRINGS = "pairings"
        const val KEY_SIZE = 32
        val LAST_USED_INTERVAL = 1.hours

        fun Clock.nowMillis() = Instant.fromEpochMilliseconds(now().toEpochMilliseconds())

        fun List<BrowserPairingRecord>.minima() = associate { it.identity.id to it.identity.minimumSecurityGeneration }

        fun decodeOrNull(value: String): ByteArray? = value
            .takeIf(String::isNotEmpty)
            ?.let { runCatching { Base64.decode(it) }.getOrNull() }
    }
}

/** Shared by both transports. Missing keys of existing signed pairings need explicit recovery. */
internal class BrowserSigningKeys(
    private val store: KeyValueStore,
    private val logRepository: LogRepository,
    private val canCreate: suspend () -> Boolean,
) {
    private val mutex = Mutex()
    private val preference = store.getString(KEY, "")

    private var logged = false
    val available: Flow<Boolean> = preference.map { value ->
        decode(value)?.also { it.fill(0) } != null
    }

    private fun decode(value: String): ByteArray? =
        runCatchingNonFatal { Base64.decode(value) }.getOrNull()?.takeIf { it.size == SEED_SIZE }

    suspend fun seed(crypto: CryptoGenerator): ByteArray = mutex.withLock {
        val stored = store.getAll().bind()[KEY]
        (stored as? String)?.let(::decode)?.let { return@withLock it }
        if (!canCreate()) {
            if (!logged) {
                val message = "Browser signing key unavailable. Check paired browsers."
                logRepository.post("BrowserSigningKeys", message, LogLevel.ERROR)
                logged = true
            }
            throw BrowserRequestException(BrowserError.NOT_ALLOWED)
        }
        crypto.seed(SEED_SIZE).also { preference.setAndCommit(Base64.encode(it)).bind() }
    }

    private companion object {
        const val KEY = "browser_identity_seed"
        const val SEED_SIZE = 32
    }
}
