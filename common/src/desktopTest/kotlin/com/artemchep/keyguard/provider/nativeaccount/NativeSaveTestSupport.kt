@file:Suppress("TooManyFunctions") // The rows and readers the tests of the save share.

package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOfAuth
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.codec.WhatFields
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlin.test.assertEquals
import kotlin.time.Instant

/** TEST ONLY: a new row's id. */
internal fun newCipherId(): String = ItemIds.text(newItemId())

/** TEST ONLY: [value] as the stored form writes it. */
internal fun <T> json(
    serializer: KSerializer<T>,
    value: T,
): String = NativeStrictJson.encodeToString(serializer, value)

/** TEST ONLY: a JSON string. */
internal fun text(value: String): String = json(String.serializer(), value)

/** TEST ONLY: a file key of 32 bytes, in base64 as a row holds it. */
internal const val TEST_FILE_KEY_BASE64 = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="

/** TEST ONLY: [TEST_FILE_KEY_BASE64] as a payload holds it: in lower-case hexadecimal. */
internal val TEST_FILE_KEY_HEX: String = (0 until 32).joinToString("") { it.toString(16).padStart(2, '0') }

/** TEST ONLY: an attachment as a payload holds it, its members as given. */
internal fun attachmentJson(
    blob: String,
    size: Long = 2,
    name: String = "a",
    key: String? = TEST_FILE_KEY_HEX,
): String = buildString {
    append("""{"name":${text(name)},"size":$size""")
    if (key != null) append(""","key":"$key"""")
    append(""","blob":"$blob"}""")
}

/** TEST ONLY: a plain note with [name]. */
internal fun noteRow(
    name: String,
    cipherId: String = newCipherId(),
    notes: String? = null,
) = BitwardenCipher(
    accountId = "",
    cipherId = cipherId,
    revisionDate = TEST_NOW,
    service = BitwardenService(),
    name = name,
    notes = notes,
    favorite = false,
    reprompt = BitwardenCipher.RepromptType.None,
    type = BitwardenCipher.Type.SecureNote,
    secureNote = BitwardenCipher.SecureNote(),
)

/** TEST ONLY: a login with [uris], each with an id of its own unless empty. */
internal fun loginRow(
    name: String,
    cipherId: String = newCipherId(),
    password: String? = "pw",
    uris: List<BitwardenCipher.Login.Uri> = emptyList(),
) = BitwardenCipher(
    accountId = "",
    cipherId = cipherId,
    revisionDate = TEST_NOW,
    service = BitwardenService(),
    name = name,
    notes = null,
    favorite = false,
    reprompt = BitwardenCipher.RepromptType.None,
    type = BitwardenCipher.Type.Login,
    login = BitwardenCipher.Login(username = "me", password = password, uris = uris),
)

/** TEST ONLY: an address. */
internal fun uri(
    uri: String,
    id: String = "",
) = BitwardenCipher.Login.Uri(uri = uri, elementId = ElementId(id))

/**
 * TEST ONLY: a login with every kind of member the stored form has, ids of its own on every
 * element: a new item's save draws others, so a test reads them from the row it gave.
 */
internal fun fullRow(
    ids: ItemIds,
    clock: ULong,
    cipherId: String = newCipherId(),
    folderId: String? = null,
): BitwardenCipher {
    val time = Instant.parse("2026-01-02T03:04:05Z")
    val elementId = { ElementId(ids.drawn(clock)) }
    return BitwardenCipher(
        accountId = "",
        cipherId = cipherId,
        folderId = folderId,
        revisionDate = time,
        createdDate = time,
        archivedDate = Instant.parse("2026-02-01T00:00:00Z"),
        expiredDate = Instant.parse("2027-01-01T00:00:00Z"),
        service = BitwardenService(),
        name = "Bank",
        notes = "Branch 12",
        favorite = true,
        ignoredAlerts = mapOf(
            BitwardenCipher.IgnoreAlertType.DUPLICATE to
                BitwardenCipher.IgnoreAlertData(Instant.parse("2026-11-18T00:00:00Z")),
        ),
        tags = listOf(BitwardenCipher.Tag("work"), BitwardenCipher.Tag("home")),
        fields = listOf(
            BitwardenCipher.Field("PIN", "1234", type = BitwardenCipher.Field.Type.Hidden, elementId = elementId()),
            BitwardenCipher.Field("Q", "A", type = BitwardenCipher.Field.Type.Text, elementId = elementId()),
        ),
        links = listOf(BitwardenCipher.Link(remoteCipherId = newCipherId())),
        customIcon = KeePassIcon.World,
        reprompt = BitwardenCipher.RepromptType.None,
        type = BitwardenCipher.Type.Login,
        login = fullLogin(time, elementId),
        passwordHistory = listOf(
            BitwardenCipher.Login.PasswordHistory(password = "old", lastUsedDate = time, elementId = elementId()),
        ),
    )
}

/** TEST ONLY: a login with every member, ids of its own on every element. */
private fun fullLogin(
    time: Instant,
    elementId: () -> ElementId,
) = BitwardenCipher.Login(
    username = "me",
    password = "pw",
    passwordRevisionDate = time,
    uris = listOf(
        BitwardenCipher.Login.Uri(
            uri = "https://b.example",
            match = BitwardenCipher.Login.Uri.MatchType.Host,
            signatures = listOf(BitwardenCipher.Login.Uri.Signature("AA:BB")),
            elementId = elementId(),
        ),
        BitwardenCipher.Login.Uri(uri = "https://a.example", elementId = elementId()),
    ).reversed(),
    fido2Credentials = listOf(
        BitwardenCipher.Login.Fido2Credentials(
            credentialId = "cred",
            keyType = "public-key",
            keyAlgorithm = "ECDSA",
            keyCurve = "P-256",
            keyValue = "value",
            rpId = "example.com",
            rpName = "Example",
            counter = "0",
            userHandle = "user",
            discoverable = "true",
            creationDate = time,
            elementId = elementId(),
        ),
    ),
    totp = "otpauth://totp/x?secret=ABC",
)

/** TEST ONLY: what the entry [id] sets, deletes and names, opened again from its stored bytes. */
internal fun NativeTestAccount.openedWhat(id: Id): WhatFields = database.transactionWithResult {
    val store = store()
    val (header, _) = entryBytes(id)
    val read = Entries(primitives).read(header).ok()
    val collection = store.statementHoldings().collectionOfAuth(read.fields.place.auth)
    val keys = checkNotNull(store.workingKeys(read.key, collection))
    try {
        Entries(primitives).openWhat(read, keys).ok()
    } finally {
        keys.wipe()
    }
}

/** TEST ONLY: the values of the payload of the entry [id], opened from its stored bytes, by path. */
internal fun NativeTestAccount.payload(id: Id): Map<String, String> = database.transactionWithResult {
    checkNotNull(store().payloadValues(id)).associate { it.path to it.value }
}

/** TEST ONLY: [answer] as saved, each entry it signed judged to count. */
internal fun NativeTestAccount.counts(answer: NativeSaveAnswer): NativeSaveAnswer.Saved {
    val saved = answer as? NativeSaveAnswer.Saved ?: error("Not saved: $answer")
    saved.entries.forEach { assertEquals("Counts", verdict(it), "Each entry of a save counts.") }
    return saved
}

/** TEST ONLY: a new item from [row], saved, with each entry counting. */
internal fun NativeTestAccount.add(row: BitwardenCipher): NativeSaveAnswer.Saved =
    counts(save(NativeChange.NewItem(row)))

/**
 * TEST ONLY: writes [json] at [path] of the item [cipherId] of the account's collection as a
 * newer build would, past the save, which writes nothing format 1 does not name; then
 * rebuilds the rows.
 */
internal fun NativeTestAccount.writtenByNewerBuild(
    cipherId: String,
    path: String,
    json: String,
): Id {
    val headers = write(
        WritePlace.Collection(collection),
        checkNotNull(ItemIds.item(cipherId)),
        now.toEpochMilliseconds().toULong(),
        listOf(value(path, json)),
    )
    rebuild(now)
    return headers.single().id
}

/** TEST ONLY: the values of [values] by path. */
internal fun List<PayloadValue>.byPath(): Map<String, String> = associate { it.path to it.value }

/**
 * TEST ONLY: records the blob [hex] as sealed on this device, of a file of [fileSize] bytes:
 * the row sealing writes, with no file, for the tests of the save alone.
 */
internal fun NativeTestAccount.blobSealed(
    hex: String,
    fileSize: Long,
) {
    database.nativeBlobQueries.insert(
        accountId = accountId,
        blobId = hex.hexToByteArray(),
        size = com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobStoredSize(fileSize),
        state = "held",
        keptBy = "rule",
    )
}
