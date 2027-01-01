// The requests of `AddCipher` for a native account, and the helpers each of them needs.
@file:Suppress("TooManyFunctions")

package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.exception.NativeAccountNotSupportedException
import com.artemchep.keyguard.common.exception.NativeFileTooLargeException
import com.artemchep.keyguard.common.exception.NativeFileUnreadableException
import com.artemchep.keyguard.common.exception.NativeMoveNotSupportedException
import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.bitwarden.Cipher
import com.artemchep.keyguard.feature.home.vault.add.toBaselineRequest
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeSealedBlob
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRead
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.nativeAccountIds
import com.artemchep.keyguard.provider.nativeaccount.save.requireSaved
import com.artemchep.keyguard.provider.nativeaccount.save.workedOutOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.serializer
import kotlin.io.encoding.Base64
import kotlin.time.Instant

// The requests of `AddCipher` that write to a native account: a
// new item is the one change given a row, an edit is the difference between the item as its
// form would show it and the form as it is saved, and the sources of a merge go to the trash
// or the archive in the same save.

/** Builds a row from a request and the row it edits, as `AddCipher` does. */
internal typealias CipherBuilder = suspend (request: CreateRequest, old: BitwardenCipher?) -> BitwardenCipher

/**
 * The parts the edit form changes: what it does not carry, such as an
 * item's expiry, its creation date or its ignored alerts, is never signed by an edit. The
 * person's own, `/favorite` and `/folderId`, go to their view of the item in the same save.
 * The parts of a card, an identity, a bank account, a driver's license and a passport are the
 * ones format 1 names ([FormatNames.V1]).
 */
internal val NATIVE_EDIT_PARTS: Set<String> = buildSet {
    add("/type")
    add("/name")
    add("/notes")
    add("/reprompt")
    add("/customIcon")
    add("/iconImage")
    add("/login/username")
    add("/login/password")
    add("/login/passwordRevisionDate")
    add("/login/totp")
    FormatNames.V1.item.parts.keys.filterTo(this) { pointer ->
        listOf("/card/", "/identity/", "/bankAccount/", "/driversLicense/", "/passport/").any(pointer::startsWith)
    }
    add("/secureNote")
    add("/sshKey")
    add("/gpgKey")
    add("/environment")
    // Lists.
    add(FIELDS)
    add(TAGS)
    add(LINKS)
    add(ATTACHMENTS)
    add(PASSWORD_HISTORY)
    add(URIS)
    add(FIDO2_CREDENTIALS)
    // The person's own.
    add("/favorite")
    add("/folderId")
}

private const val FIELDS = "/fields"
private const val TAGS = "/tags"
private const val LINKS = "/links"
private const val ATTACHMENTS = "/attachments"
private const val PASSWORD_HISTORY = "/passwordHistory"
private const val URIS = "/login/uris"
private const val FIDO2_CREDENTIALS = "/login/fido2Credentials"

/** A staged upload cannot stand in for a sealed native blob. */
internal fun requireNoStagedNativeFile(request: CreateRequest) {
    if (request.attachments.any { it is CreateRequest.Attachment.Staged }) {
        throw NativeSaveRefusedException(NativeRefusal.FileNotSealed)
    }
}

/**
 * [this] with no earlier passwords of a source of its merge that is of a native account and not
 * of the account the merge writes to: an earlier password is a secret the other account was
 * never given. What the merge replaces of such a source, its password, one-time code and hidden
 * fields, still goes into the history: its user saw them in the form. A merge inside one native
 * account keeps them all.
 */
internal fun CreateRequest.withoutEarlierPasswordsLeaving(nativeAccountIds: Set<String>): CreateRequest {
    val merge = merge ?: return this
    val target = ownership?.accountId
    val sources = merge.sources.map { source ->
        val accountId = source.value.accountId
        if (accountId in nativeAccountIds && accountId != target) {
            EditSource(source.value.copy(passwordHistory = emptyList()), source.version)
        } else {
            source
        }
    }
    return copy(merge = merge.copy(sources = sources))
}

/**
 * Of the requests, those of a native account and the account each writes to, read outside the
 * lock: an edit writes to its row's account, a new item to the account it names. A request
 * that brings a staged file fails here, so that nothing is sealed or written for it, a new
 * folder neither.
 */
internal fun Map<String?, CreateRequest>.nativeAccountsOf(database: Database): Map<String?, String> {
    val rows = keys
        .filterNotNull()
        .mapNotNull { cipherId -> database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull() }
        .associateBy { it.cipherId }
    val targets = values.mapNotNull { it.ownership2?.accountId ?: it.ownership?.accountId }
    val native = database.nativeAccountIds(targets + rows.values.map { it.accountId })
    if (native.isEmpty()) return emptyMap()
    return mapNotNull { (cipherId, request) ->
        val old = rows[cipherId]
        val target = request.ownership2?.accountId ?: request.ownership?.accountId
        if (target !in native && old?.accountId !in native) return@mapNotNull null
        requireNoStagedNativeFile(request)
        val accountId = old?.accountId ?: target ?: return@mapNotNull null
        cipherId to accountId
    }.toMap()
}

/**
 * The files of one call that go into native accounts, sealed outside the lock and before the
 * save: each new file of a request into a blob of its account. Once the
 * save is written they are [release]d; where it is not, [discardUnreleased] deletes them, so that no
 * blob is left that no item lists. A file the app copied for the picker is deleted once its
 * save is written, as a staged upload's is.
 */
internal class NativeSealedFiles(blobs: NativeBlobStore) {
    private val batch = NativeBlobBatch(blobs)
    private val sealed = linkedMapOf<String?, MutableMap<String, NativeSealedBlob>>()
    private val sources = mutableListOf<Pair<FileService, String>>()

    /** The rows whose files were sealed again, as they were read then: their saves name them. */
    private val reads = linkedMapOf<String, NativeRead>()

    /** The account of each source of a copy, as it was read before the lock: see [sourceAccountOf]. */
    private val sourceAccounts = linkedMapOf<String, String>()

    /** The blobs sealed for the request or the item [cipherId], by the id of the attachment. */
    fun of(cipherId: String?): Map<String, NativeSealedBlob> = sealed[cipherId].orEmpty()

    /**
     * The row [cipherId] as [reseal] read it, where it sealed its files again: a save that makes
     * a copy of it with them names it, and is handed back where the row changed since.
     */
    fun readOf(cipherId: String): NativeRead? = reads[cipherId]

    /**
     * Records that the source [cipherId] of a copy was read, before the lock, as a row of
     * [accountId]: a cipher id of a native account is its item's id, which another account may
     * hold too once the row is gone.
     */
    fun recordSource(
        cipherId: String,
        accountId: String,
    ) {
        sourceAccounts[cipherId] = accountId
    }

    /** The account the source [cipherId] of a copy was read of before the lock; null where it was not there. */
    fun sourceAccountOf(cipherId: String): String? = sourceAccounts[cipherId]

    /** Seals each file of [request], the request of [cipherId], into a blob of [accountId]. */
    suspend fun seal(
        cipherId: String?,
        accountId: String,
        request: CreateRequest,
        fileService: FileService,
    ) {
        request.attachments
            .filterIsInstance<CreateRequest.Attachment.Local>()
            .forEach { file ->
                val blob = sealFile(fileService, file, accountId)
                sealed.getOrPut(cipherId) { linkedMapOf() }[file.id] = blob
                if (file.openSource == null) sources += fileService to file.uri.toString()
            }
    }

    /**
     * Seals [file] into a blob of [accountId]. A failure to open or read it becomes
     * an error that names nothing: the platform's may hold the file's address, and so its name.
     * Cancellation stays as it is.
     */
    // Only cancellation and the local, path-free size error can leave here.
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private suspend fun sealFile(
        fileService: FileService,
        file: CreateRequest.Attachment.Local,
        accountId: String,
    ): NativeSealedBlob = try {
        val source = file.openSource?.invoke() ?: fileService.readFromFile(file.uri.toString())
        source.use { batch.seal(accountId, it) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw e.withoutFileDetails()
    }

    /**
     * Seals the file of each attachment of the native row [row], the item [cipherId] at
     * [revision], again into a new blob of [accountId] under a new key, for a copy.
     */
    suspend fun reseal(
        cipherId: String,
        accountId: String,
        row: BitwardenCipher,
        revision: Long,
    ) {
        reads[cipherId] = NativeRead(NativeRowKind.Cipher, cipherId, revision)
        recordSource(cipherId, accountId)
        row.attachments
            .filterIsInstance<BitwardenCipher.Attachment.Remote>()
            .forEach { attachment ->
                val blobId = nativeBlobIdOf(attachment.url) ?: return@forEach
                val key = attachment.keyBase64?.let(Base64::decode) ?: return@forEach
                val blob = try {
                    batch.reseal(accountId, blobId, key)
                } finally {
                    key.fill(0)
                }
                sealed.getOrPut(cipherId) { linkedMapOf() }[attachment.id] = blob
            }
    }

    /** The save that lists the blobs is written. */
    fun release() {
        batch.release()
        sources.forEach { (fileService, uri) -> runCatching { fileService.deleteManagedSourceFile(uri) } }
    }

    suspend fun <T> discardUnreleased(block: suspend () -> T): T = batch.discardUnreleased(block)
}

/**
 * The error to report where a file could not be sealed. Any other than the size error may hold
 * the file's name, path or address, so its replacement names nothing and carries no cause.
 */
internal fun Throwable.withoutFileDetails(): Throwable =
    this as? NativeFileTooLargeException ?: NativeFileUnreadableException()

internal fun NativeSealedBlob.toAttachment(
    id: String,
    name: String,
) = BitwardenCipher.Attachment.Remote(
    id = id,
    url = url,
    fileName = name,
    keyBase64 = keyBase64,
    size = fileSize,
)

/**
 * [this] row of a native account with each file the request brings as the attachment its
 * sealed blob makes: the file's name and size, the file key, and the
 * blob's id as `kgblob:` and its hex. A native row never holds a file that waits.
 */
internal fun BitwardenCipher.withSealedFiles(sealed: Map<String, NativeSealedBlob>): BitwardenCipher = copy(
    attachments = attachments.map { attachment ->
        when (attachment) {
            is BitwardenCipher.Attachment.Remote -> attachment

            is BitwardenCipher.Attachment.Local -> {
                val blob = checkNotNull(sealed[attachment.id]) {
                    "A file of a native account is sealed before its save."
                }
                blob.toAttachment(attachment.id, attachment.fileName)
            }
        }
    },
)

/**
 * One call's changes to native accounts, by account: each account's are one save, run in the
 * caller's transaction, and every one of them is written or none.
 */
internal class NativeCipherSaves(private val nativeSave: NativeAccountSave) {
    private val changes = linkedMapOf<String, MutableList<NativeChange>>()
    private val reads = linkedMapOf<String, MutableList<NativeRead>>()
    private val rows = linkedMapOf<String, MutableList<BitwardenCipher>>()

    val accountIds: Set<String> get() = changes.keys

    fun isEmpty(): Boolean = changes.isEmpty()

    /** Adds [change] of the account [accountId], decided on the row [read]; [row] is a row it makes. */
    fun add(
        accountId: String,
        change: NativeChange,
        read: NativeRead? = null,
        row: BitwardenCipher? = null,
    ) {
        changes.getOrPut(accountId) { mutableListOf() } += change
        read?.let { reads.getOrPut(accountId) { mutableListOf() } += it }
        row?.let { rows.getOrPut(accountId) { mutableListOf() } += it }
    }

    /**
     * Saves each account's changes in the transaction of [database], and then what the device
     * worked out of the rows they made. An answer that is not saved throws, which rolls the
     * whole transaction back.
     */
    fun saveIn(
        database: Database,
        onItemFailure: ((Int) -> Unit)? = null,
    ) {
        changes.forEach { (accountId, list) ->
            val items = rows[accountId].orEmpty()
            val save = NativeSave(
                changes = list,
                reads = reads[accountId].orEmpty(),
                // Import batches create items of one account. The save may reorder
                // writes and also write folders, so look up the actual failed row.
                onCipherFailure = onItemFailure?.let { report ->
                    { id ->
                        val index = items.indexOfFirst { it.cipherId == id }
                        if (index >= 0) report(index)
                    }
                },
            )
            val saved = nativeSave.inTransaction(database, accountId, save).requireSaved()
            nativeSave.workedOutOf(database, accountId, saved, items)
        }
    }
}

/**
 * A new item of a native account from [request]: the row [build] makes of it with a new id,
 * in the collection the request names, or else in the account's one collection.
 */
internal suspend fun nativeNewItem(
    request: CreateRequest,
    build: CipherBuilder,
): NativeChange.NewItem {
    requireNoStagedNativeFile(request)
    val collectionIds = request.ownership?.collectionIds.orEmpty()
    if (collectionIds.size > 1) {
        // An item of a native account is in one collection.
        throw NativeAccountNotSupportedException()
    }
    val row = build(request, null)
    return NativeChange.NewItem(
        row = row,
        collection = collectionIds.singleOrNull(),
    )
}

/**
 * An edit of the native row [old] by [request], as the difference between the request its form
 * gives for the item untouched and [request], both made into rows by [build] the same way. What
 * the round through the form alters is in both, and is not signed; what `build` works out from
 * the request, the earlier password and the password's date, is in the second only, and is
 * signed with the password.
 *
 * The baseline is made from the row as stored, which is the row the form was opened with: the
 * request names its revision, and the save hands back a row written since.
 */
@Suppress("ThrowsCount") // Each reason an edit cannot be signed has an error of its own.
internal suspend fun nativeEdit(
    old: Cipher,
    request: CreateRequest,
    getPasswordStrength: GetPasswordStrength,
    build: CipherBuilder,
): Pair<NativeChange.Rows, NativeRead> {
    // AddCipher verifies this version before building the edit and again in the write transaction.
    val revision = requireNotNull(request.expectedVersion).counter
    val ownership = request.ownership
    if (ownership?.accountId != old.accountId) {
        // An edit does not move an item to another account: a copy does.
        throw NativeAccountNotSupportedException()
    }
    if (ownership.collectionIds.isNotEmpty() && ownership.collectionIds != old.data_.collectionIds.toSet()) {
        // A move between two collections writes where the item came from, which is not built.
        throw NativeMoveNotSupportedException()
    }
    requireNoStagedNativeFile(request)
    val secret = old.data_.toDomain(getPasswordStrength, revision = old.dataRevCounter)
    val baseline = secret.toBaselineRequest(now = request.now)
    val (before, after) = withoutCommonNewElements(
        before = build(baseline, old.data_).withTagsSpelledAs(old.data_),
        after = build(request.withCertificatesOf(old.data_), old.data_).withTagsSpelledAs(old.data_),
    )
    val change = NativeChange.Rows(
        before = before,
        after = after,
        parts = NATIVE_EDIT_PARTS,
        ordered = reorderedLists(before, after),
        // Only the conflict review screen acknowledges the other versions of a field.
        shown = false,
    )
    val read = NativeRead(NativeRowKind.Cipher, old.cipherId, revision)
    return change to read
}

/** Stage a verified source in the same signed save as the destination, using the transaction's row. */
internal fun NativeCipherSaves.moveSource(
    row: Cipher,
    action: CreateRequest.Merge.PostAction,
    now: Instant,
) {
    val path = when (action) {
        CreateRequest.Merge.PostAction.TRASH -> "/deletedDate"

        CreateRequest.Merge.PostAction.ARCHIVE -> {
            if (row.data_.archivedDate != null) return
            "/archivedDate"
        }
    }
    val date = NativeStrictJson.encodeToString(Instant.serializer(), now)
    add(
        accountId = row.accountId,
        change = NativeChange.Parts(
            cipherId = row.cipherId,
            parts = listOf(NativePartChange.Set(path, date, whole = true)),
        ),
        read = NativeRead(NativeRowKind.Cipher, row.cipherId, row.dataRevCounter),
    )
}

/**
 * The lists of [after] the user put in order: where the elements that were there in [before]
 * stand in another order, or where a new element stands before one that was there. A new
 * element that comes after every element that was there needs no order, nor one taken out.
 * An element is named by its id; one with no id, or with an id met before in its list, is new.
 */
private fun reorderedLists(
    before: BitwardenCipher,
    after: BitwardenCipher,
): Set<String> = buildSet {
    fun check(
        pointer: String,
        was: List<String>,
        now: List<String>,
    ) {
        val wasIds = was.ids()
        val wasSet = wasIds.toSet()
        // Each element of [now] by its id where it was there, else null: a new one.
        val seen = mutableSetOf<String>()
        val nowIds = now.map { id -> id.takeIf { it in wasSet && seen.add(it) } }
        val kept = nowIds.filterNotNull()
        val keptSet = kept.toSet()
        val moved = kept != wasIds.filter { it in keptSet }
        val newBeforeOld = nowIds.indexOfFirst { it == null }
            .let { first -> first >= 0 && nowIds.drop(first).any { it != null } }
        if (moved || newBeforeOld) add(pointer)
    }
    check(FIELDS, before.fields.map { it.elementId.value }, after.fields.map { it.elementId.value })
    check(
        URIS,
        before.login?.uris.orEmpty().map { it.elementId.value },
        after.login?.uris.orEmpty().map { it.elementId.value },
    )
    check(
        FIDO2_CREDENTIALS,
        before.login?.fido2Credentials.orEmpty().map { it.elementId.value },
        after.login?.fido2Credentials.orEmpty().map { it.elementId.value },
    )
    check(ATTACHMENTS, before.attachments.map { it.id }, after.attachments.map { it.id })
    // A tag's and a link's id is worked out from it: the same one twice is one element.
    check(LINKS, before.links.map { it.remoteCipherId }.distinct(), after.links.map { it.remoteCipherId }.distinct())
    check(TAGS, before.tags.map { it.name }.distinct(), after.tags.map { it.name }.distinct())
}

private fun List<String>.ids(): List<String> = filter { it.isNotEmpty() }.distinct()

/**
 * Both rows without the new elements they share: an element with no id that the builder makes
 * the same in both, such as an earlier password worked out from a value the form rounds, is no
 * edit of the user. Without an id it could not be matched, and would be signed as new.
 */
private fun withoutCommonNewElements(
    before: BitwardenCipher,
    after: BitwardenCipher,
): Pair<BitwardenCipher, BitwardenCipher> {
    fun <T> split(
        was: List<T>,
        now: List<T>,
        isNew: (T) -> Boolean,
    ): Pair<List<T>, List<T>> {
        val keptNow = now.toMutableList()
        val keptWas = was.filterNot { element ->
            val match = keptNow.indexOfFirst { isNew(it) && it == element }
                .takeIf { isNew(element) && it >= 0 }
            match?.let(keptNow::removeAt) != null
        }
        return keptWas to keptNow
    }
    val (fieldsWas, fieldsNow) = split(before.fields, after.fields) { it.elementId.isEmpty() }
    val (historyWas, historyNow) = split(before.passwordHistory, after.passwordHistory) { it.elementId.isEmpty() }
    val (urisWas, urisNow) = split(before.login?.uris.orEmpty(), after.login?.uris.orEmpty()) {
        it.elementId.isEmpty()
    }
    val (passkeysWas, passkeysNow) = split(
        before.login?.fido2Credentials.orEmpty(),
        after.login?.fido2Credentials.orEmpty(),
    ) { it.elementId.isEmpty() }
    return before.copy(
        fields = fieldsWas,
        passwordHistory = historyWas,
        login = before.login?.copy(uris = urisWas, fido2Credentials = passkeysWas),
    ) to after.copy(
        fields = fieldsNow,
        passwordHistory = historyNow,
        login = after.login?.copy(uris = urisNow, fido2Credentials = passkeysNow),
    )
}

/**
 * [this] with the certificates of each address of the row [old] whose element it is and whose
 * text it still has, where it holds none: the form's own rule (`createUriWithPreservedSignatures`),
 * applied where a form restored after the app was killed forgot what its addresses were opened
 * with. An address its user changed has no certificates, as the form gives it.
 */
private fun CreateRequest.withCertificatesOf(old: BitwardenCipher): CreateRequest {
    val held = old.login?.uris.orEmpty()
        .filter { !it.elementId.isEmpty() && it.signatures.isNotEmpty() }
        .associateBy { it.elementId.value }
    if (held.isEmpty()) return this
    return copy(
        uris = uris
            .map { uri ->
                val stored = held[uri.elementId.value]
                if (stored == null || uri.signatures.isNotEmpty() || stored.uri != uri.uri) return@map uri
                uri.copy(
                    signatures = stored.signatures.map { DSecret.Uri.Signature(it.certFingerprintSha256) },
                )
            }
            .toPersistentList(),
    )
}

/**
 * [this] with each tag that the form trimmed spelled as the row [old] holds it: a tag's id is
 * worked out from its name, and the form's spelling would name another element.
 */
private fun BitwardenCipher.withTagsSpelledAs(old: BitwardenCipher): BitwardenCipher {
    val spelling = old.tags
        .groupBy { it.name.trim() }
        .mapValues { (_, tags) -> tags.first().name }
    return copy(
        tags = tags.map { tag ->
            spelling[tag.name]?.let(BitwardenCipher::Tag) ?: tag
        },
    )
}
