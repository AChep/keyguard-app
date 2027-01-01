package com.artemchep.keyguard.provider.nativeaccount.blob

import com.artemchep.keyguard.common.exception.NativeAttachmentElsewhereException
import com.artemchep.keyguard.common.exception.NativeAttachmentUnreadableException
import com.artemchep.keyguard.common.exception.NativeCopyFileElsewhereException
import com.artemchep.keyguard.common.exception.NativeFileTooLargeException
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.util.getHttpCode
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.BlobIdStream
import com.artemchep.keyguard.feature.nativeaccount.codec.Blobs
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.PIECE_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadDirProvider
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadScope
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeSha256Stream
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobKeptBy
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import com.artemchep.keyguard.provider.nativeaccount.store.NativeCleanupKind
import com.artemchep.keyguard.util.io.atomic.AtomicDirectoryDestination
import com.artemchep.keyguard.util.io.atomic.AtomicDirectoryPermissions
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.ParentDirectoryPolicy
import com.artemchep.keyguard.util.io.atomic.SyncLevel
import com.artemchep.keyguard.util.io.atomic.SynchronizationPolicy
import com.artemchep.keyguard.util.io.atomic.writePrivatelyAtomically
import com.artemchep.keyguard.util.io.source
import com.artemchep.keyguard.util.io.toKotlinxIoPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.RawSource
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/** The scheme of an attachment's `url` that names its blob. */
const val NATIVE_BLOB_SCHEME = "kgblob:"

/** A file is at most 100 MiB before it is sealed. */
val NATIVE_FILE_MAX_BYTES: Long = NativeAttachmentDownloads.All.maxBytes

/** The default automatic download limit, in plaintext bytes. */
val NATIVE_RULE_FILE_MAX_BYTES: Long = NativeAttachmentDownloads.Default.maxBytes

/**
 * The smallest blob, one empty piece, and the largest, of a file of 100 MiB.
 * A size outside them that a payload lists is no blob's: such a blob is never fetched.
 */
const val NATIVE_BLOB_MIN_BYTES: Long = 16L
const val NATIVE_BLOB_MAX_BYTES: Long = 104_883_200L

/** `true` where a blob can be [size] bytes as stored: a size another device wrote is checked by this first. */
fun nativeBlobSizeFits(size: ULong): Boolean =
    size >= NATIVE_BLOB_MIN_BYTES.toULong() && size <= NATIVE_BLOB_MAX_BYTES.toULong()

/** How long a blob fetched on demand stays unopened before a sweep lets it go (the app's choice). */
private val DEMAND_CACHE_TIME = 1.days

/** How often, at most, the time a blob was used is written (the app's choice). */
private val USED_WRITE_TIME = 1.hours

/** What sealing adds to each piece: the tag of XChaCha20-Poly1305. */
private const val PIECE_TAG_SIZE = 16

/** A file key: 32 random bytes, used for one blob. */
private const val FILE_KEY_SIZE = 32

/** The bytes of the random name of one sealing operation. */
private const val OPERATION_ID_SIZE = 16

private const val BLOB_NAMESPACE = "native_blobs"
private const val SEALING_NAMESPACE = "native_sealing"
private const val SEALED_FILE_NAME = "blob"

/** The name in the sealing directory of a blob that is being fetched, before its id. */
private const val FETCH_PREFIX = "fetch-"

/**
 * The size of the blob of a file of [fileSize] bytes, as stored, which a payload lists: the file
 * and 16 bytes for each piece; an empty file is one empty piece.
 */
fun nativeBlobStoredSize(fileSize: Long): Long {
    require(fileSize >= 0) { "A file's size is not negative." }
    val pieces = maxOf(1L, (fileSize + PIECE_SIZE - 1) / PIECE_SIZE)
    return fileSize + PIECE_TAG_SIZE * pieces
}

/** Peer listings give sealed sizes. On demand excludes even an empty file. */
internal fun nativeBlobKeptByRule(
    storedSize: Long,
    rule: NativeAttachmentDownloads,
): Boolean = rule != NativeAttachmentDownloads.OnDemand &&
    storedSize <= nativeBlobStoredSize(rule.maxBytes)

/** An offline rule has a waiter like a manual open and counts toward intake like sync. */
enum class NativeBlobFetchReason {
    Sync,
    OfflineRule,
    Manual,
    ;

    val hasWaiter: Boolean get() = this != Sync
    val automatic: Boolean get() = this != Manual
}

/** The caller owns the returned key and clears it after opening the file. */
internal fun nativeAttachmentKey(encoded: String?): ByteArray = try {
    Base64.decode(encoded ?: throw NativeAttachmentUnreadableException())
} catch (_: IllegalArgumentException) {
    throw NativeAttachmentUnreadableException()
}

/** The blob an attachment's `url` names, or null where it names none. */
fun nativeBlobIdOf(url: String?): Id? = url
    ?.takeIf { it.startsWith(NATIVE_BLOB_SCHEME) }
    ?.removePrefix(NATIVE_BLOB_SCHEME)
    ?.let { hex -> runCatching { Id.parseHex(hex) }.getOrNull()?.takeIf { it.toString() == hex } }

/** A held payload references this blob. Sealing alone does not create a reference. */
internal fun Database.listsNativeBlob(
    accountId: String,
    id: Id,
): Boolean = nativeBlobItemQueries.getByBlobId(accountId, id.toByteArray()).executeAsList().isNotEmpty()

/**
 * A file sealed into a blob of the account [accountId], not listed by a
 * save yet: its file is in the account's blob directory and has its row, and the store keeps
 * it from a sweep until [NativeBlobStore.release] or [NativeBlobStore.discard].
 *
 * @property fileKey the file key, which its holder wipes; never printed.
 * @property fileSize the file's size before sealing.
 * @property storedSize the blob's size as stored.
 */
class NativeSealedBlob(
    val accountId: String,
    val id: Id,
    val fileKey: ByteArray,
    val fileSize: Long,
    val storedSize: Long,
) {
    /** The attachment's `url`: the scheme and the blob's id. */
    val url: String get() = NATIVE_BLOB_SCHEME + id

    /** The file key as a row holds it. */
    val keyBase64: String get() = Base64.encode(fileKey)

    /** The file key as an attachment's payload holds it: 32 bytes in lower-case hexadecimal. */
    val keyHex: String get() = fileKey.toHexString()

    override fun toString(): String = "NativeSealedBlob($id, $storedSize)"
}

/**
 * The blob files of native accounts. Each account has
 * a directory of blob files, each named by its blob's id in hexadecimal with a row in
 * `nativeBlob`, and a directory of files that are being sealed, one directory for each
 * running operation. Both are in the app's own files, beside the pending uploads, on every
 * platform.
 *
 * A file is sealed outside the vault's lock, before the save that lists it. Until that save
 * is written or given up, this store keeps the blob from [sweep], which deletes what no
 * running operation owns: anything in the sealing directory, a blob file with no row, and a
 * row (and its file) that no payload the device holds lists.
 *
 * Nothing here logs or throws a file key, a file's bytes or a file's name.
 */
// One store for the blob files: sealing, opening, fetching and the blobs' lifetime share what the
// running operations own.
@Suppress("TooManyFunctions", "LargeClass")
class NativeBlobStore(
    private val db: VaultDatabaseManager,
    private val dirProvider: PendingUploadDirProvider,
    private val crypto: NativeAccountCrypto,
    private val clock: Clock = Clock.System,
) {
    companion object {
        private const val TAG = "NativeBlobStore"
    }

    private val primitives = Primitives(crypto)

    private val blobs = Blobs(primitives)

    /**
     * What running operations own, as `‹account›/‹name›`, each with how many own it: a sealing
     * directory, a blob's id, or a blob being fetched.
     */
    private val owned = MutableStateFlow(emptyMap<String, Int>())

    /** Local checks in progress, distinct from ownership of a running network download. */
    private val recovering = MutableStateFlow(emptySet<Pair<String, Id>>())

    /** TEST ONLY: coordinate an owner of the local check and a waiter. */
    internal var onRecoveryClaim: suspend (Id, Boolean) -> Unit = { _, _ -> }

    /** TEST ONLY: called by a sweep between its read of the wanted rows and its claim on [Id]'s fetch. */
    internal var beforeSweepClaim: suspend (Id) -> Unit = {}

    suspend fun blobDirectory(accountId: String): AtomicDirectoryDestination =
        dirProvider.get(PendingUploadScope(accountId = accountId, namespace = BLOB_NAMESPACE))

    suspend fun sealingDirectory(accountId: String): AtomicDirectoryDestination =
        dirProvider.get(PendingUploadScope(accountId = accountId, namespace = SEALING_NAMESPACE))

    // ---------------------------------------------------------------- sealing

    /**
     * Seals the file [source] into a new blob of the account [accountId] under a new file key:
     * read in pieces of 65,536 bytes and never held whole, written into a directory of this
     * operation, and moved into the blob directory under its id once whole, with its row. The
     * caller closes [source], and hands the blob to [release] once its save is written, or to
     * [discard] where it is not.
     *
     * @throws IOException where the file is larger than 100 MiB or cannot be read or written.
     */
    // Any failure, cancellation too, leaves no blob behind: nothing lists it yet.
    @Suppress("TooGenericExceptionCaught")
    suspend fun seal(
        accountId: String,
        source: Source,
    ): NativeSealedBlob = handedOut(release = { discard(listOf(it)) }) {
        val operation = crypto.randomBytes(OPERATION_ID_SIZE).toHexString()
        val directory = sealingDirectory(accountId)
            .resolveDirectory(AtomicPathComponent.parse(operation))
        val fileKey = crypto.randomBytes(FILE_KEY_SIZE)
        var ownedId: Id? = null
        var moved: Path? = null
        own(accountId, operation)
        try {
            val written = writePrivatelyAtomically(
                destination = directory.resolve(AtomicPathComponent.parse(SEALED_FILE_NAME)),
                parentDirectories = ParentDirectoryPolicy.CreateMissing(AtomicDirectoryPermissions.OwnerOnly),
                synchronization = SynchronizationPolicy.Prefer(
                    preferred = SyncLevel.FileAndNamespaceSynchronized,
                    minimum = SyncLevel.FileSynchronized,
                ),
            ) { sink -> sealInto(source, sink, fileKey) }
            written.receipt.requireCleanupComplete()
            val sealed = written.value
            own(accountId, sealed.id.toString())
            ownedId = sealed.id
            val blobDirectory = blobDirectory(accountId).path.toKotlinxIoPath()
            SystemFileSystem.createDirectories(blobDirectory)
            val target = Path(blobDirectory, sealed.id.toString())
            check(!SystemFileSystem.exists(target)) { "A blob with this id is on the device already." }
            SystemFileSystem.atomicMove(Path(directory.path.toKotlinxIoPath(), SEALED_FILE_NAME), target)
            moved = target
            db.mutate(TAG) { database ->
                database.nativeBlobQueries.insert(
                    accountId = accountId,
                    blobId = sealed.id.toByteArray(),
                    size = sealed.storedSize,
                    state = NativeBlobState.HELD,
                    keptBy = NativeBlobKeptBy.PINNED,
                )
            }.bind()
            NativeSealedBlob(accountId, sealed.id, fileKey, sealed.fileSize, sealed.storedSize)
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                fileKey.fill(0)
                ownedId?.let { id ->
                    moved?.let { path ->
                        // The insert can commit and then throw while notifying observers.
                        // No caller has received this file yet.
                        deleteQuietly(path)
                        deleteUnlistedRows(accountId, listOf(id))
                    }
                    disown(accountId, id.toString())
                }
            }
            throw e
        } finally {
            withContext(NonCancellable) {
                runCatching { deleteRecursively(directory.path.toKotlinxIoPath()) }
                disown(accountId, operation)
            }
        }
    }

    private class Sealed(
        val id: Id,
        val fileSize: Long,
        val storedSize: Long,
    )

    /** Seals [source] piece by piece into [sink], working out the blob's id as it goes. */
    private fun sealInto(
        source: Source,
        sink: Sink,
        fileKey: ByteArray,
    ): Sealed {
        val sha256 = nativeSha256Stream()
        try {
            return sealPieces(source, sink, fileKey, blobs.idStream(sha256))
        } finally {
            sha256.close()
        }
    }

    private fun sealPieces(
        source: Source,
        sink: Sink,
        fileKey: ByteArray,
        id: BlobIdStream,
    ): Sealed {
        var index = 0L
        var fileSize = 0L
        var storedSize = 0L
        while (true) {
            val piece = readUpTo(source, PIECE_SIZE)
            try {
                fileSize += piece.size
                if (fileSize > NATIVE_FILE_MAX_BYTES) throw NativeFileTooLargeException()
                val last = source.exhausted()
                val sealed = blobs.sealPiece(fileKey, index, last, piece)
                sink.write(sealed)
                id.update(sealed)
                storedSize += sealed.size
                if (last) break
                index += 1
            } finally {
                piece.fill(0)
            }
        }
        return Sealed(id.finish(), fileSize, storedSize)
    }

    // ---------------------------------------------------------------- opening

    /**
     * The file of the blob [blobId] of the account [accountId], opened under [fileKey] as it is
     * read: each piece's tag is checked before anything of it is handed on, and a blob that ends
     * before its last piece, or goes on after it, fails. The device's own file is not hashed
     * again: its id is checked when it comes from elsewhere.
     *
     * @throws NativeAttachmentUnreadableException where the blob is not on the device.
     */
    // Any failure, cancellation too, lets the blob go before it is handed on.
    @Suppress("TooGenericExceptionCaught")
    suspend fun open(
        accountId: String,
        blobId: Id,
        fileKey: ByteArray,
    ): RawSource = handedOut(release = { it.close() }) {
        val path = blobPath(accountId, blobId)
        val name = blobId.toString()
        // Owned while it is read: a sweep does not let a cache go that is open.
        own(accountId, name)
        try {
            if (!SystemFileSystem.exists(path)) throw NativeAttachmentUnreadableException()
            markUsed(accountId, blobId)
            val input = SystemFileSystem.source(path).buffered()
            NativeBlobSource(input, blobs, fileKey.copyOf()) { disown(accountId, name) }
        } catch (e: Throwable) {
            disown(accountId, name)
            throw e
        }
    }

    /**
     * Reads for both downloads and offline verification. Only a confirmed mismatch
     * of the sealed bytes warrants replacing a file. A wrong key leaves it intact.
     */
    internal suspend fun <T> readAttachment(
        accountId: String,
        id: Id,
        fileKey: ByteArray,
        read: suspend (Source) -> T,
    ): T {
        try {
            val input = fileKey.useAndClear { open(accountId, id, it) }
            return input.buffered().use { read(it) }
        } catch (e: NativeAttachmentUnreadableException) {
            runCatchingUnlessCancelled { invalidateIfMissing(accountId, id, failure = e) }
                .onFailure(e::addSuppressed)
            throw e
        }
    }

    /**
     * Recheck under the same claim as crash recovery. A file cannot be replaced during
     * the check. The next fetch can recover a staged file or request a new one.
     */
    internal suspend fun invalidateIfMissing(
        accountId: String,
        id: Id,
        failure: IOException? = null,
    ) = withContext(Dispatchers.IO) {
        withLocalClaim(accountId, id) {
            val path = blobPath(accountId, id)
            // A read that failed authentication needs a content check. For a file missing
            // on open or during reconciliation a fresh existence check is enough.
            val verify = failure is NativeAttachmentUnreadableException
            if (SystemFileSystem.exists(path) && (!verify || matchesStoredId(path, id))) return@withLocalClaim
            db.mutate(TAG) { database ->
                database.transaction {
                    database.nativeBlobQueries.updateState(NativeBlobState.WANTED, accountId, id.toByteArray())
                    database.attachmentOfflineQueries.clearNativeBlob(
                        errorCode = failure?.getHttpCode()?.toLong(),
                        accountId = accountId,
                        nativeBlobId = id.toByteArray(),
                    )
                }
            }.bind()
        }
        Unit
    }

    /**
     * Seals the file of the blob [blobId] of [accountId] again into a new blob under a new file
     * key, for a copy of its item: it is read through [open] and never
     * held whole. A copy does not wait for a file that is on another device.
     *
     * @throws NativeCopyFileElsewhereException where the blob is not on this device.
     */
    suspend fun reseal(
        accountId: String,
        blobId: Id,
        fileKey: ByteArray,
    ): NativeSealedBlob {
        if (!isHeld(accountId, blobId)) throw NativeCopyFileElsewhereException()
        return sealAndClose(accountId, open(accountId, blobId, fileKey).buffered())
    }

    /** A copy owns its input. If closing it fails, the caller never receives the new blob. */
    @Suppress("TooGenericExceptionCaught")
    internal suspend fun sealAndClose(
        accountId: String,
        source: Source,
    ): NativeSealedBlob {
        var made: NativeSealedBlob? = null
        return try {
            source.use { seal(accountId, it).also { blob -> made = blob } }
        } catch (e: Throwable) {
            made?.let { discard(listOf(it)) }
            throw e
        }
    }

    /** `true` where the blob [blobId] of [accountId] is held: its row says so, and its file is here. */
    suspend fun isHeld(
        accountId: String,
        blobId: Id,
    ): Boolean {
        val row = db.mutate(TAG) { database ->
            database.nativeBlobQueries.getByBlobId(accountId, blobId.toByteArray()).executeAsOneOrNull()
        }.bind()
        return row?.state == NativeBlobState.HELD &&
            withContext(Dispatchers.IO) { SystemFileSystem.exists(blobPath(accountId, blobId)) }
    }

    // ---------------------------------------------------------------- fetching

    /**
     * The blob [blobId] of [accountId] is to be opened: [NativeBlobWant.Held] where it is here;
     * else, where a payload the device holds lists it, it is wanted from now on, with the size
     * that payload lists, and kept as fetched on demand unless the rule keeps it already.
     * [NativeBlobWant.NotListed] where no held payload lists it.
     *
     * @throws NativeAttachmentUnreadableException where the held payloads list it with no size
     * a blob can have: it is never fetched.
     */
    suspend fun wantOnDemand(
        accountId: String,
        blobId: Id,
    ): NativeBlobWant {
        val want = db.mutate(TAG) { database ->
            database.transactionWithResult<NativeBlobWant> {
                val store = storeOf(database, accountId) ?: return@transactionWithResult NativeBlobWant.NotListed
                val row = database.nativeBlobQueries.getByBlobId(accountId, blobId.toByteArray()).executeAsOneOrNull()
                when {
                    row?.state == NativeBlobState.HELD -> NativeBlobWant.Held

                    row != null -> NativeBlobWant.Wanted

                    else -> {
                        val sizes = store.listedBlobSizes(blobId, until = ::nativeBlobSizeFits)
                        if (sizes.isEmpty()) return@transactionWithResult NativeBlobWant.NotListed
                        // Each size is another device's: checked before it is taken as a number.
                        val size = sizes.firstOrNull(::nativeBlobSizeFits)?.toLong()
                            ?: throw NativeAttachmentUnreadableException()
                        database.nativeBlobQueries.insert(
                            accountId = accountId,
                            blobId = blobId.toByteArray(),
                            size = size,
                            state = NativeBlobState.WANTED,
                            keptBy = if (store.keepsAutomatically(size)) {
                                NativeBlobKeptBy.RULE
                            } else {
                                NativeBlobKeptBy.DEMAND
                            },
                        )
                        NativeBlobWant.Wanted
                    }
                }
            }
        }.bind()
        // A row that says held with no file: fetched again.
        val path = blobPath(accountId, blobId)
        if (want == NativeBlobWant.Held && !withContext(Dispatchers.IO) { SystemFileSystem.exists(path) }) {
            invalidateIfMissing(accountId, blobId, failure = NativeAttachmentElsewhereException())
            return NativeBlobWant.Wanted
        }
        return want
    }

    /** A rule change can stop a transfer that an earlier queue already started. */
    internal suspend fun stillAutomatic(fetch: NativeBlobFetch): Boolean = db.mutate(TAG) { database ->
        val token = database.nativeAccountToken(fetch.accountId) ?: return@mutate false
        nativeBlobKeptByRule(fetch.size, token.attachmentDownloads)
    }.bind()

    /** The blobs of [accountId] that the device wants and fetches by itself: those kept by the rule. */
    suspend fun wantedByRule(accountId: String): List<Id> = db.mutate(TAG) { database ->
        val rule = database.nativeAccountToken(accountId)?.attachmentDownloads ?: return@mutate emptyList()
        // Repair a lost original under the same limit as a replica, preserving its ownership.
        database.nativeBlobQueries.getByState(accountId, NativeBlobState.WANTED).executeAsList()
            .filter { it.keptBy != NativeBlobKeptBy.DEMAND && nativeBlobKeptByRule(it.size, rule) }
            .map { Id.of(it.blobId) }
    }.bind()

    /** Prevent eviction for the whole operation, including cancellation and failed opens. */
    internal inline fun <T> withHold(
        accountId: String,
        blobId: Id,
        block: () -> T,
    ): T {
        val name = blobId.toString()
        own(accountId, name)
        return try {
            block()
        } finally {
            disown(accountId, name)
        }
    }

    /**
     * Starts or goes on fetching the wanted blob [blobId] of [accountId]: the bytes go to a file
     * of its own in the sealing directory, and its id is worked out as they arrive; what an
     * earlier fetch left there is read once and gone on from. Null where the blob is not wanted
     * here, another fetch has it, or no payload the device holds lists it with a size a blob can
     * have that is not in [tried]. The caller ends it with [finishFetch], [pauseFetch] or
     * [abandonFetch].
     *
     * The size asked for is one a held payload lists: the row's where it is one of them, else
     * the first. The row takes that size only once the blob is held. A whole file of it
     * that a fetch left before a crash, moved into the blob directory before its row
     * was marked ([keepMoved]) or still in the sealing directory
     * ([keepStaged]), is kept first where its id checks and the device may keep it at its
     * length, and then there is nothing to fetch: what an earlier fetch left is not cut to the
     * size asked for before that.
     */
    // Any failure, cancellation too, lets the fetch go: the caller owns nothing then.
    @Suppress("TooGenericExceptionCaught")
    suspend fun beginFetch(
        accountId: String,
        blobId: Id,
        tried: Set<Long> = emptySet(),
        reason: NativeBlobFetchReason = NativeBlobFetchReason.Sync,
    ): NativeBlobFetch? = withRecovery(accountId, blobId) {
        val name = FETCH_PREFIX + blobId
        if (!tryOwn(accountId, name)) return@withRecovery null
        val fetch = try {
            val chosen = db.mutate(TAG) { database ->
                database.transactionWithResult<Long?> {
                    sizeToFetch(database, accountId, blobId, tried, reason)
                }
            }.bind()
            when {
                chosen == null -> null

                keepMoved(accountId, blobId) || keepStaged(accountId, blobId) -> null

                else -> handedOut(release = { it.close() }) {
                    openFetch(accountId, blobId, chosen)
                }
            }
        } catch (e: Throwable) {
            disown(accountId, name)
            throw e
        }
        if (fetch == null) disown(accountId, name)
        fetch
    }

    /**
     * The size to fetch the wanted blob [blobId] of [accountId] at. Use the row's size where a
     * held payload lists it and it is not in [tried], else the first such size another lists.
     * Only an open or offline pin can request a size above the device limit.
     * The row takes the size only once the blob is held ([finishFetch]),
     * so that each session tries the sizes for itself. Null where the blob is not wanted, or
     * none is left.
     */
    @Suppress("ReturnCount") // Not wanted, no account, no size left, or the size.
    private fun sizeToFetch(
        database: Database,
        accountId: String,
        blobId: Id,
        tried: Set<Long>,
        reason: NativeBlobFetchReason,
    ): Long? {
        val row = database.nativeBlobQueries.getByBlobId(accountId, blobId.toByteArray()).executeAsOneOrNull()
            ?.takeIf { it.state == NativeBlobState.WANTED }
            ?: return null
        val store = storeOf(database, accountId) ?: return null
        fun allowed(size: Long) = size !in tried &&
            (reason.hasWaiter || store.keepsAutomatically(size))
        val sizes = store.listedBlobSizes(blobId, automatic = reason.automatic) {
            it == row.size.toULong() && nativeBlobSizeFits(it) && allowed(row.size)
        }.filter(::nativeBlobSizeFits)
            .map { it.toLong() }
            .filter(::allowed)
        return row.size.takeIf { it in sizes } ?: sizes.firstOrNull()
    }

    /**
     * Marks the wanted blob [blobId] of [accountId] held at [size].
     * The account may have lost access while the file
     * was in flight. Recheck its listing under the same lock that marks it held.
     */
    private fun markFetched(
        database: Database,
        accountId: String,
        blobId: Id,
        size: Long,
    ): Boolean {
        val row = database.nativeBlobQueries.getByBlobId(accountId, blobId.toByteArray()).executeAsOneOrNull()
        val store = storeOf(database, accountId)
        if (row?.state != NativeBlobState.WANTED || store == null || !mayKeepAt(database, store, blobId, size)) {
            return false
        }
        // Use the current row and rule even if they changed during the transfer. A
        // competing listing can also have led an open to a larger size than requested.
        val reason = if (row.keptBy == NativeBlobKeptBy.RULE && !store.keepsAutomatically(size)) {
            NativeBlobKeptBy.DEMAND
        } else {
            row.keptBy
        }
        database.transaction {
            if (size != row.size || reason != row.keptBy) {
                database.nativeBlobQueries.updateSizeAndKeptBy(size, reason, accountId, blobId.toByteArray())
            }
            // Fetched now: used now.
            database.nativeBlobQueries.markHeld(clock.now().toEpochMilliseconds(), accountId, blobId.toByteArray())
        }
        return true
    }

    /**
     * Keeps the file of the wanted blob [blobId] of [accountId] that is in the blob directory
     * already, where its id checks and the device may keep it at its length ([mayKeepAt]): a
     * fetch moved it there and ended before its row was marked held. That fetch may have been at
     * another size the payloads list than its row's, so the file's own length is checked, not
     * the row's. The caller owns the fetch of the blob; this owns the blob while it reads it.
     * Returns whether it is held now.
     *
     * Its row is read again under the lock, and what is done is decided and done there: a row
     * that says held keeps its file (a fetch marked it after the caller read the row); a whole
     * file of a row still wanted is marked held at its length ([markFetched]); a file that is not
     * whole goes, only while its row still does not say held.
     */
    private suspend fun keepMoved(
        accountId: String,
        blobId: Id,
    ): Boolean = withContext(Dispatchers.IO) {
        val path = blobPath(accountId, blobId)
        if (!SystemFileSystem.exists(path)) return@withContext false
        withHold(accountId, blobId) {
            // Outside the lock: the hash reads the whole file. The length it is whole at, if it is.
            val whole = SystemFileSystem.metadataOrNull(path)?.size
                ?.takeIf { nativeBlobSizeFits(it.toULong()) && matchesStoredId(path, blobId) }
            db.mutate(TAG) { database ->
                val row = database.nativeBlobQueries.getByBlobId(accountId, blobId.toByteArray()).executeAsOneOrNull()
                when {
                    row?.state == NativeBlobState.HELD -> true

                    whole != null && markFetched(database, accountId, blobId, whole) -> true

                    else -> {
                        if (whole == null) deleteQuietly(path)
                        false
                    }
                }
            }.bind()
        }
    }

    /**
     * Keeps the whole file of the wanted blob [blobId] of [accountId] that a fetch left in the
     * sealing directory: all of its bytes came, and the fetch ended before it moved the file. It
     * may have been at another size the payloads list than the one asked for now, so the file's
     * own length is checked. Where the device may keep it at that length ([mayKeepAt]) and its
     * id checks, it is moved into the blob directory and its row marked held ([markFetched]), as
     * [finishFetch] would have; else it stays, for a fetch to go on from or start over. The
     * caller owns the fetch of the blob. Returns whether it is held now.
     */
    private suspend fun keepStaged(
        accountId: String,
        blobId: Id,
    ): Boolean = withContext(Dispatchers.IO) {
        val staged = Path(sealingDirectory(accountId).path.toKotlinxIoPath(), FETCH_PREFIX + blobId)
        val length = SystemFileSystem.metadataOrNull(staged)?.size
            ?.takeIf { nativeBlobSizeFits(it.toULong()) }
            ?: return@withContext false
        // First a length the device may keep it at, under the lock: only then is the file read
        // whole, outside it. A part of the blob has no such length, as a rule.
        val keepable = db.mutate(TAG) { database ->
            val row = database.nativeBlobQueries.getByBlobId(accountId, blobId.toByteArray()).executeAsOneOrNull()
            val store = storeOf(database, accountId)
            row?.state == NativeBlobState.WANTED && store != null && mayKeepAt(database, store, blobId, length)
        }.bind()
        if (!keepable || idOfFile(staged) != blobId) return@withContext false
        val name = blobId.toString()
        own(accountId, name)
        try {
            val target = moveIn(accountId, name, staged)
            val kept = db.mutate(TAG) { database -> markFetched(database, accountId, blobId, length) }.bind()
            if (!kept) deleteQuietly(target)
            kept
        } finally {
            disown(accountId, name)
        }
    }

    /**
     * `true` where the device may keep a whole file of the blob [blobId] in [store] of
     * [length] bytes, by what it holds now: a held payload of a collection it reads lists that
     * length (`NativeAccountStore.readBlobSizes`); or a kept copy holds the blob, and a held
     * payload lists that length. The payloads of a collection the device stopped reading stay
     * held, in its kept copy; the copy holds only the blobs that were held when it was fixed,
     * and a file that came after is not kept for it.
     */
    private fun mayKeepAt(
        database: Database,
        store: NativeAccountStore,
        blobId: Id,
        length: Long,
    ): Boolean {
        val size = length.toULong()
        return size in store.readBlobSizes(blobId) { it == size } ||
            (
                size in store.listedBlobSizes(blobId) { it == size } &&
                    NativeKeptCopies(database, store).holdsBlob(blobId)
                )
    }

    /** A disappearing file is missing. A transient read error is no proof of damage. */
    private fun matchesStoredId(
        path: Path,
        id: Id,
    ): Boolean = try {
        idOfFile(path) == id
    } catch (e: IOException) {
        if (SystemFileSystem.exists(path)) throw e
        false
    }

    /** The id of the blob in the file [path], read piece by piece. */
    private fun idOfFile(path: Path): Id {
        val sha256 = nativeSha256Stream()
        try {
            val id = blobs.idStream(sha256)
            hashPrefix(path, Long.MAX_VALUE, id)
            return id.finish()
        } finally {
            sha256.close()
        }
    }

    // Any failure closes what was opened: the caller owns nothing then.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun openFetch(
        accountId: String,
        blobId: Id,
        size: Long,
    ): NativeBlobFetch {
        val directory = sealingDirectory(accountId).path.toKotlinxIoPath()
        SystemFileSystem.createDirectories(directory)
        val path = Path(directory, FETCH_PREFIX + blobId)
        var received = SystemFileSystem.metadataOrNull(path)?.size ?: 0L
        if (received > size) {
            SystemFileSystem.delete(path, mustExist = false)
            received = 0L
        }
        val sha256 = nativeSha256Stream()
        try {
            val id = blobs.idStream(sha256)
            // What an earlier fetch left is read once, piece by piece, for the id.
            if (received > 0) hashPrefix(path, received, id)
            val sink = SystemFileSystem.sink(path, append = received > 0).buffered()
            return NativeBlobFetch(accountId, blobId, size, received, received, path, sink, sha256, id)
        } catch (e: Throwable) {
            sha256.close()
            throw e
        }
    }

    private fun hashPrefix(
        path: Path,
        length: Long,
        id: BlobIdStream,
    ) = SystemFileSystem.source(path).buffered().use { source ->
        val buffer = ByteArray(PIECE_SIZE)
        var left = length
        while (left > 0) {
            val n = source.readAtMostTo(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
            if (n == -1) break
            id.update(buffer, 0, n)
            left -= n
        }
    }

    /**
     * Ends [fetch] once all of its bytes came: the blob is kept, moved into the blob directory
     * and marked held at the fetch's size and kept for its reason, only where its id is the one
     * asked for, its row is still wanted and it is still eligible to be kept. Otherwise
     * the file is deleted. Returns whether it was kept.
     */
    suspend fun finishFetch(fetch: NativeBlobFetch): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        val accountId = fetch.accountId
        val name = fetch.id.toString()
        own(accountId, name)
        try {
            val id = fetch.finish()
            if (id != fetch.id || fetch.received != fetch.size) {
                deleteQuietly(fetch.path)
                return@withContext false
            }
            val target = moveIn(accountId, name, fetch.path)
            val kept = db.mutate(TAG) { database ->
                markFetched(database, accountId, fetch.id, fetch.size)
            }.bind()
            if (!kept) deleteQuietly(target)
            kept
        } finally {
            disown(accountId, name)
            disown(accountId, FETCH_PREFIX + name)
        }
    }

    /** Moves the whole file [from] of the blob [name] of [accountId] into the blob directory, in place of one there. */
    private suspend fun moveIn(
        accountId: String,
        name: String,
        from: Path,
    ): Path {
        val blobDirectory = blobDirectory(accountId).path.toKotlinxIoPath()
        SystemFileSystem.createDirectories(blobDirectory)
        val target = Path(blobDirectory, name)
        SystemFileSystem.delete(target, mustExist = false)
        SystemFileSystem.atomicMove(from, target)
        return target
    }

    /** Stops [fetch] where it is: what came stays for the next one. */
    suspend fun pauseFetch(fetch: NativeBlobFetch) = withContext(NonCancellable + Dispatchers.IO) {
        try {
            fetch.close()
        } finally {
            if (fetch.received == 0L) deleteQuietly(fetch.path)
            disown(fetch.accountId, FETCH_PREFIX + fetch.id)
        }
    }

    /** Stops [fetch] and deletes what came of it. */
    suspend fun abandonFetch(fetch: NativeBlobFetch) = withContext(NonCancellable + Dispatchers.IO) {
        try {
            fetch.close()
        } finally {
            deleteQuietly(fetch.path)
            disown(fetch.accountId, FETCH_PREFIX + fetch.id)
        }
    }

    // ---------------------------------------------------------------- handing

    /**
     * The blob [blobId] of [accountId] as stored, from byte [from], to hand to a peer that may
     * have it; null where it is not held here. It is kept from a sweep until the source is closed.
     * It is opened at [from]: nothing before it is read.
     */
    suspend fun openStored(
        accountId: String,
        blobId: Id,
        from: Long,
    ): Source? = handedOut(release = { it?.close() }) {
        val name = blobId.toString()
        own(accountId, name)
        try {
            val path = blobPath(accountId, blobId)
            if (!SystemFileSystem.exists(path)) {
                disown(accountId, name)
                return@handedOut null
            }
            val source = nativeFileAt(path, from)
            OwnedSource(source) { disown(accountId, name) }.buffered()
        } catch (e: IOException) {
            disown(accountId, name)
            throw e
        }
    }

    /**
     * Runs [block] on the IO dispatcher and gives what it made, which is open or claimed. Where
     * the caller does not get it, as a cancellation that arrives as the block returns throws in
     * its place, it is [release]d: its handle closed, its claim let go.
     */
    // Any failure, cancellation too: what the caller did not get is released, and it goes on.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> handedOut(
        release: suspend (T) -> Unit,
        block: suspend CoroutineScope.() -> T,
    ): T {
        var made: Made<T>? = null
        try {
            return withContext(Dispatchers.IO) { block().also { made = Made(it) } }
        } catch (e: Throwable) {
            made?.let { withContext(NonCancellable) { release(it.value) } }
            throw e
        }
    }

    private class Made<T>(val value: T)

    // ---------------------------------------------------------------- the blobs' lifetime

    /** The save that lists [sealed] is written: its payload keeps it from now on. */
    fun release(sealed: Collection<NativeSealedBlob>) {
        sealed.forEach { disown(it.accountId, it.id.toString()) }
    }

    /** Give up [sealed]. A failed notification can follow a successful save, so keep listed blobs. */
    suspend fun discard(sealed: Collection<NativeSealedBlob>) = withContext(NonCancellable + Dispatchers.IO) {
        sealed.groupBy { it.accountId }.forEach { (accountId, list) ->
            val removed = deleteUnlistedRows(accountId, list.map { it.id })
            removed.forEach { id ->
                // A failed directory lookup leaves the file for the next sweep.
                runCatching { blobPath(accountId, id) }.getOrNull()?.let(::deleteQuietly)
            }
            list.forEach { blob ->
                blob.fileKey.fill(0)
                disown(accountId, blob.id.toString())
            }
        }
    }

    /**
     * SQLDelight notifies queries before running afterCommit callbacks. Check the
     * durable item index under the write lock. If the database is unavailable,
     * leave the decision to [sweep] instead of deleting a possibly committed file.
     */
    private suspend fun deleteUnlistedRows(
        accountId: String,
        ids: List<Id>,
    ): Set<Id> = runCatching {
        db.mutate(TAG) { database ->
            database.transactionWithResult {
                val unlisted = ids.filterNotTo(mutableSetOf()) { id -> database.listsNativeBlob(accountId, id) }
                unlisted.forEach { id -> database.nativeBlobQueries.deleteByBlobId(accountId, id.toByteArray()) }
                unlisted
            }
        }.bind()
    }.getOrDefault(emptySet())

    /**
     * Deletes what the account [accountId] keeps that no running operation owns: anything in its
     * sealing directory; the row and the file of each blob that no payload the device holds
     * lists, whatever its item's state (an item deleted for good keeps its blobs until the clock
     * erases its payloads); and each blob file that has no row. The sync runs it, and the purge
     * after it.
     *
     * Each blob file is decided under the lock a blob's row is written under: its row is read,
     * and whether an operation owns it is checked, at the time it is deleted. A sealing owns its
     * blob before the file is moved in and until its save is written or given up, and the row is
     * inserted before that save; so a file that is there is owned or has its row.
     */
    suspend fun sweep(accountId: String) = withContext(Dispatchers.IO) {
        // What discarding a kept copy freed while it was open: deleted by name, as discarding does.
        deleteFreed(accountId)
        val directory = blobDirectory(accountId).path.toKotlinxIoPath()
        val sealing = sealingDirectory(accountId).path.toKotlinxIoPath()
        // First: a whole file a fetch left before a crash, moved in or not, is kept, and its row
        // marked held. Else the row of one fetched on demand, which nobody waits for after the
        // crash, would go, and its file after it.
        keepWholeFiles(accountId, list(directory), list(sealing))
        db.mutate(TAG) { database ->
            database.transaction { dropUnlisted(database, accountId) }
        }.bind()
        // An operation's directory is made after the operation owns its random name, and
        // deleted before it lets it go; a name never comes twice. What a fetch left stays
        // while its blob is wanted, for the next fetch to go on from.
        val left = list(sealing).filter { !isOwned(accountId, it.name) }
        if (left.isNotEmpty()) {
            db.mutate(TAG) { database ->
                left.forEach { file ->
                    if (isOwned(accountId, file.name)) return@forEach
                    val row = file.name.removePrefix(FETCH_PREFIX)
                        .takeIf { file.name.startsWith(FETCH_PREFIX) }
                        ?.let(::idOfName)
                        ?.let { id ->
                            database.nativeBlobQueries.getByBlobId(accountId, id.toByteArray()).executeAsOneOrNull()
                        }
                    if (row?.state != NativeBlobState.WANTED) deleteRecursively(file)
                }
            }.bind()
        }
        val files = list(directory)
        if (files.isEmpty()) return@withContext
        db.mutate(TAG) { database ->
            files.forEach { file ->
                // A fetch, or another sweep that keeps a moved file, claims the fetch of a blob
                // first and the blob a moment later: a file whose fetch is claimed is left to it.
                if (isOwned(accountId, file.name) || isOwned(accountId, FETCH_PREFIX + file.name)) return@forEach
                val row = idOfName(file.name)?.let {
                    database.nativeBlobQueries.getByBlobId(accountId, it.toByteArray()).executeAsOneOrNull()
                }
                if (row?.state != NativeBlobState.HELD) deleteRecursively(file)
            }
        }.bind()
    }

    /** Recheck the reviewed files under the vault lock. Leave every payload and listing intact. */
    internal suspend fun clearCache(
        accountId: String,
        entries: Set<NativeCacheEntry>,
    ): Int {
        if (entries.isEmpty()) return 0
        val removed = db.mutate(TAG) { database ->
            database.transactionWithResult {
                val store = storeOf(database, accountId) ?: return@transactionWithResult 0
                if (store.device == null || store.isStopped() || store.isBelowMinimum()) return@transactionWithResult 0
                val held = database.nativeBlobQueries.getByState(accountId, NativeBlobState.HELD).executeAsList()
                val ciphers = database.cipherQueries.getDataNamingNativeBlobs(accountId).executeAsList()
                val clearable = database.nativeStoredFiles(accountId, held, ciphers)
                    .mapNotNull { it.cacheEntry }
                    .filter { it in entries }
                    .filterNot { isOwned(accountId, it.id.toString()) || isOwned(accountId, FETCH_PREFIX + it.id) }
                clearable.forEach { entry ->
                    database.nativeBlobQueries.deleteByBlobId(accountId, entry.id.toByteArray())
                    // The existing cleanup queue survives a crash and checks for new owners before unlinking.
                    database.nativeCleanupQueries.insert(
                        accountId = accountId,
                        account = store.account.host.toString(),
                        kind = NativeCleanupKind.BLOB,
                        target = entry.id.toString(),
                    )
                }
                clearable.size
            }
        }.bind()
        if (removed > 0) deleteFreed(accountId)
        return removed
    }

    /**
     * Deletes the blob files of [accountId] that discarding a kept copy freed, as the list
     * `nativeCleanup` keeps them: each by its name, see [deleteFreedFile], and the row of each
     * that went, or is no longer to go, leaves the list. One that is open stays on the list, for
     * the sweep after it is closed. It runs no sweep: no other file is touched.
     */
    suspend fun deleteFreed(accountId: String) {
        val rows = db.mutate(TAG) { database ->
            database.nativeCleanupQueries.getByAccountIdAndKind(accountId, NativeCleanupKind.BLOB).executeAsList()
        }.bind()
        rows.forEach { row ->
            if (!deleteFreedFile(accountId, row.target)) return@forEach
            db.mutate(TAG) { database -> database.nativeCleanupQueries.deleteByCleanupId(row.cleanupId) }.bind()
        }
    }

    /**
     * Deletes the file of the blob [name], in hexadecimal, of [accountId], that discarding a kept
     * copy freed: under the lock a blob's row is written under, where no running operation owns
     * it and its blob has no row. `true` where it leaves the list: the file is gone, or its blob
     * has a row again, which keeps the file; `false` where it is open or could not be deleted.
     */
    suspend fun deleteFreedFile(
        accountId: String,
        name: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val id = idOfName(name) ?: return@withContext true
        val path = blobPath(accountId, id)
        db.mutate(TAG) { database ->
            when {
                isOwned(accountId, name) || isOwned(accountId, FETCH_PREFIX + name) -> false

                database.nativeBlobQueries.getByBlobId(accountId, id.toByteArray()).executeAsOneOrNull() != null -> true

                else -> {
                    runCatching { deleteRecursively(path) }
                    !SystemFileSystem.exists(path)
                }
            }
        }.bind()
    }

    /**
     * Keeps the whole file of each wanted blob of [accountId] that a fetch left before a crash:
     * of [moved], in the blob directory, those it moved before its row was marked held
     * ([keepMoved]); of [sealing], in the sealing directory, those it did not move yet
     * ([keepStaged]). A blob that a fetch owns now is left to it.
     */
    private suspend fun keepWholeFiles(
        accountId: String,
        moved: List<Path>,
        sealing: List<Path>,
    ) {
        val staged = sealing.mapNotNull { file -> file.name.takeIf { it.startsWith(FETCH_PREFIX) } }
            .map { it.removePrefix(FETCH_PREFIX) }
        val names = (moved.map { it.name } + staged).distinct()
        if (names.isEmpty()) return
        val wanted = db.mutate(TAG) { database ->
            database.nativeBlobQueries.getByState(accountId, NativeBlobState.WANTED).executeAsList()
                .mapTo(HashSet()) { Id.of(it.blobId).toString() }
        }.bind()
        names.forEach { name ->
            if (name !in wanted) return@forEach
            val id = idOfName(name) ?: return@forEach
            beforeSweepClaim(id)
            recoverWhole(accountId, id)
        }
    }

    /** Recover a completed download on first open, even before a sync or a sweep has run. */
    internal suspend fun recoverWhole(
        accountId: String,
        blobId: Id,
    ): Boolean = withLocalClaim(accountId, blobId) {
        onRecoveryClaim(blobId, true)
        isHeld(accountId, blobId) || keepMoved(accountId, blobId) || keepStaged(accountId, blobId)
    } ?: false

    /** Serialize local checks and skip the file while a network transfer owns it. */
    private suspend fun <T> withLocalClaim(
        accountId: String,
        blobId: Id,
        block: suspend () -> T,
    ): T? = withRecovery(accountId, blobId) {
        val name = FETCH_PREFIX + blobId
        if (!tryOwn(accountId, name)) return@withRecovery null
        try {
            block()
        } finally {
            disown(accountId, name)
        }
    }

    /**
     * A sweep, another open or a session may already be checking the local file. Wait for
     * that check, then recheck the result even if its owner was cancelled. Never wait here
     * for a network transfer, which reports progress through the sessions.
     */
    private suspend fun <T> withRecovery(
        accountId: String,
        blobId: Id,
        block: suspend () -> T,
    ): T {
        val key = accountId to blobId
        while (key in recovering.getAndUpdate { it + key }) {
            onRecoveryClaim(blobId, false)
            recovering.first { key !in it }
        }
        return try {
            block()
        } finally {
            recovering.update { it - key }
        }
    }

    /**
     * Drops the rows of the blobs of [accountId] that no held payload lists with a size a blob
     * can have, of any item; and those of blobs fetched on demand that nobody has open and
     * nobody used for a day, or that nobody waits for any more: a cache. A
     * wanted row whose size no held payload lists takes one that one lists. A blob a kept copy
     * holds stays (`keep.blobsKept`).
     */
    private fun dropUnlisted(
        database: Database,
        accountId: String,
    ) {
        val store = storeOf(database, accountId) ?: return
        val now = clock.now().toEpochMilliseconds()
        // A blob a kept copy holds stays until the copy is discarded, whatever the rules for
        // the others say.
        val kept = NativeKeptCopies(database, store).blobsKept()
        // An offline pin protects a cache entry from expiry, never from losing its listing.
        val offline = database.attachmentOfflineQueries.getNativeBlobIds(accountId).executeAsList()
            .mapTo(mutableSetOf(), Id::of)
        database.nativeBlobQueries.getByAccountId(accountId).executeAsList().forEach { row ->
            val id = Id.of(row.blobId)
            if (isOwned(accountId, id.toString()) || isOwned(accountId, FETCH_PREFIX + id)) return@forEach
            if (id in kept) return@forEach
            val expired = row.keptBy == NativeBlobKeptBy.DEMAND && id !in offline &&
                isExpired(row.state, row.usedAt, now)
            val sizes = if (expired) emptyList() else store.listedBlobSizes(id).filter(::nativeBlobSizeFits)
            // A size above the rule's maximum is not one the rule keeps: nobody waits to open
            // this blob (it is not owned), so a row kept by the rule takes none of those.
            val fits = sizes.map { it.toLong() }
                .filter { row.keptBy != NativeBlobKeptBy.RULE || store.keepsAutomatically(it) }
            when {
                sizes.isEmpty() -> database.nativeBlobQueries.deleteByBlobId(accountId, row.blobId)
                row.state == NativeBlobState.HELD -> Unit
                fits.isEmpty() -> database.nativeBlobQueries.deleteByBlobId(accountId, row.blobId)
                row.size !in fits -> database.nativeBlobQueries.updateSize(fits.first(), accountId, row.blobId)
            }
        }
    }

    private fun storeOf(
        database: Database,
        accountId: String,
    ): NativeAccountStore? = database.nativeAccountToken(accountId)
        ?.let { token -> NativeAccountStore(database, token, primitives) }

    private fun idOfName(name: String): Id? = runCatching { Id.parseHex(name) }.getOrNull()
        ?.takeIf { it.toString() == name }

    /** Deletes the blob directory of the removed account [accountId]; `true` where nothing of it is left. */
    suspend fun deleteBlobDirectory(accountId: String): Boolean = deleteDirectory(blobDirectory(accountId))

    /** Deletes the sealing directory of the removed account [accountId]; `true` where nothing of it is left. */
    suspend fun deleteSealingDirectory(accountId: String): Boolean = deleteDirectory(sealingDirectory(accountId))

    private suspend fun deleteDirectory(directory: AtomicDirectoryDestination): Boolean = withContext(Dispatchers.IO) {
        val path = directory.path.toKotlinxIoPath()
        runCatching { deleteRecursively(path) }
        !SystemFileSystem.exists(path)
    }

    // ---------------------------------------------------------------- files

    private suspend fun blobPath(
        accountId: String,
        blobId: Id,
    ): Path = Path(blobDirectory(accountId).path.toKotlinxIoPath(), blobId.toString())

    private fun own(
        accountId: String,
        name: String,
    ) {
        val key = "$accountId/$name"
        owned.update { it + (key to (it[key] ?: 0) + 1) }
    }

    /** Owns [name] where nobody does; `false` where someone does. */
    private fun tryOwn(
        accountId: String,
        name: String,
    ): Boolean {
        val key = "$accountId/$name"
        while (true) {
            val before = owned.value
            if (key in before) return false
            if (owned.compareAndSet(before, before + (key to 1))) return true
        }
    }

    private fun disown(
        accountId: String,
        name: String,
    ) {
        val key = "$accountId/$name"
        owned.update {
            val count = (it[key] ?: 0) - 1
            if (count > 0) it + (key to count) else it - key
        }
    }

    private fun isOwned(
        accountId: String,
        name: String,
    ): Boolean = "$accountId/$name" in owned.value

    /** Records that the blob [blobId] of [accountId] is used now, where it was not written for [USED_WRITE_TIME]. */
    private suspend fun markUsed(
        accountId: String,
        blobId: Id,
    ) {
        val now = clock.now()
        db.mutate(TAG) { database ->
            database.nativeBlobQueries.markUsed(
                usedAt = now.toEpochMilliseconds(),
                accountId = accountId,
                blobId = blobId.toByteArray(),
                writtenBefore = (now - USED_WRITE_TIME).toEpochMilliseconds(),
            )
        }.bind()
    }

    /** An abandoned request or a file not fetched or opened for [DEMAND_CACHE_TIME]. */
    private fun isExpired(
        state: String,
        usedAt: Long?,
        now: Long,
    ): Boolean = state != NativeBlobState.HELD || usedAt == null || now - usedAt > DEMAND_CACHE_TIME.inWholeMilliseconds

    private fun list(directory: Path): List<Path> = if (SystemFileSystem.exists(directory)) {
        SystemFileSystem.list(directory).toList()
    } else {
        emptyList()
    }

    private fun deleteRecursively(path: Path) {
        val metadata = SystemFileSystem.metadataOrNull(path) ?: return
        if (metadata.isDirectory) list(path).forEach(::deleteRecursively)
        SystemFileSystem.delete(path, mustExist = false)
    }

    private fun deleteQuietly(path: Path) {
        runCatching { SystemFileSystem.delete(path, mustExist = false) }
    }
}

/** Up to [count] bytes of [source]: fewer only where it ends. */
internal fun readUpTo(
    source: Source,
    count: Int,
): ByteArray {
    val buffer = ByteArray(count)
    var read = 0
    while (read < count) {
        val n = source.readAtMostTo(buffer, read, count)
        if (n == -1) break
        read += n
    }
    if (read == count) return buffer
    return buffer.copyOf(read).also { buffer.fill(0) }
}

/**
 * The file of a blob, opened piece by piece: a piece is handed on only once
 * its tag checks, as the piece of its number that ends the file or not. Where a piece does not
 * open, nothing of it is handed on and the read fails.
 */
private class NativeBlobSource(
    private val input: Source,
    private val blobs: Blobs,
    private val fileKey: ByteArray,
    private val onClose: () -> Unit,
) : RawSource {
    private val opened = kotlinx.io.Buffer()
    private var index = 0L
    private var ended = false
    private var closed = false

    override fun readAtMostTo(
        sink: kotlinx.io.Buffer,
        byteCount: Long,
    ): Long {
        while (opened.exhausted()) {
            if (ended) return -1
            openNext()
        }
        return opened.readAtMostTo(sink, byteCount)
    }

    private fun openNext() {
        val sealed = readUpTo(input, PIECE_SIZE + PIECE_TAG_SIZE)
        // Each piece but the last is whole; the last ends the file.
        val last = input.exhausted()
        val piece = blobs.openPiece(fileKey, index, last, sealed)
            ?: throw NativeAttachmentUnreadableException()
        try {
            opened.write(piece)
        } finally {
            piece.fill(0)
        }
        ended = last
        index += 1
    }

    override fun close() {
        if (closed) return
        closed = true
        fileKey.fill(0)
        opened.clear()
        try {
            input.close()
        } finally {
            onClose()
        }
    }
}

/** A source that tells [onClose] once, when it is closed. */
private class OwnedSource(
    private val input: RawSource,
    private val onClose: () -> Unit,
) : RawSource {
    private var closed = false

    override fun readAtMostTo(
        sink: kotlinx.io.Buffer,
        byteCount: Long,
    ): Long = input.readAtMostTo(sink, byteCount)

    override fun close() {
        if (closed) return
        closed = true
        try {
            input.close()
        } finally {
            onClose()
        }
    }
}

/** What [NativeBlobStore.wantOnDemand] found. */
enum class NativeBlobWant {
    /** The blob is here. */
    Held,

    /** It is wanted: a session fetches it. */
    Wanted,

    /** No payload the device holds lists it. */
    NotListed,
}

/**
 * A blob being fetched: its bytes go to [path] in the sealing directory as
 * they come, its id worked out as they do. Its holder writes [write] in order, and hands it to
 * [NativeBlobStore.finishFetch], [NativeBlobStore.pauseFetch] or
 * [NativeBlobStore.abandonFetch]. The bytes are a sealed blob: they hold no file key.
 *
 * @property size the blob's size as stored, which a held payload lists: the one this fetch
 * tries, which its row takes once the blob is held.
 * @property received how many bytes of it are in the file.
 */
class NativeBlobFetch internal constructor(
    val accountId: String,
    val id: Id,
    val size: Long,
    /** The bytes an earlier fetch left, which this one went on from: not all of it came from one peer. */
    val resumedFrom: Long,
    received: Long,
    internal val path: Path,
    private val sink: Sink,
    private val sha256: AutoCloseable,
    private val idStream: BlobIdStream,
) {
    var received: Long = received
        private set

    private var closed = false

    /** Writes the next [bytes] of the blob; it never goes past [size]. */
    fun write(bytes: ByteArray) {
        check(!closed) { "The fetch is over." }
        check(received + bytes.size <= size) { "The bytes go past the blob's end." }
        sink.write(bytes)
        idStream.update(bytes)
        received += bytes.size
    }

    /** Closes the file and gives the id of what it holds. */
    internal fun finish(): Id {
        check(!closed) { "The fetch is over." }
        closed = true
        try {
            sink.close()
        } catch (e: IOException) {
            sha256.close()
            throw e
        }
        return idStream.finish()
    }

    internal fun close() {
        if (closed) return
        closed = true
        try {
            sink.close()
        } finally {
            sha256.close()
        }
    }

    override fun toString(): String = "NativeBlobFetch($id, $received of $size)"
}
