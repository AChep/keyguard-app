package com.artemchep.keyguard.provider.bitwarden.codec

import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.codec.blob.CipherBlob
import com.artemchep.keyguard.provider.bitwarden.codec.blob.SealedCipherDocument
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.FieldCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.transformString
import com.artemchep.keyguard.provider.bitwarden.entity.CipherDataSerializer
import com.artemchep.keyguard.provider.bitwarden.entity.SealedCipherDataEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendItemEntity
import kotlin.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * The still encrypted item of an item send, without the copy of the item,
 * see [openSendItem].
 */
fun BitwardenSend.Item.Companion.encrypted(
    entity: SendItemEntity,
): BitwardenSend.Item {
    val metadata = entity.metadata
    return BitwardenSend.Item(
        itemId = metadata?.itemId,
        itemCreatedDate = metadata?.creationDate,
        itemRevisionDate = metadata?.revisionDate,
        folderName = metadata?.folderName,
        collectionNames = metadata?.collectionNames.orEmpty(),
        organizationName = metadata?.organizationName,
    )
}

/**
 * Transforms the names that the send keeps of its item. The copy of the item
 * is sealed as a whole, see [openSendItem].
 */
fun BitwardenSend.Item.transform(
    crypto: FieldCrypto,
) = copy(
    folderName = crypto.transformString(folderName),
    collectionNames = collectionNames.map { crypto.transformString(it) },
)

/**
 * Opens [sealedData], the sealed copy of [item], with [sendKey], the key of
 * its send. An item that can not be read comes back without its copy.
 */
// Whatever fails to read the copy, the rest of the send stays readable.
@Suppress("TooGenericExceptionCaught")
internal fun BitwardenAccountCrypto.openSendItem(
    item: BitwardenSend.Item,
    sealedData: JsonElement?,
    accountId: String,
    sendKey: BitwardenSymmetricKey,
    fallbackDate: Instant,
): BitwardenSend.Item = try {
    val cipher = openSendItemCipher(
        item = item,
        sealedData = requireNotNull(sealedData) { "The send has no item." },
        accountId = accountId,
        sendKey = sendKey,
        fallbackDate = fallbackDate,
    )
    item.copy(
        cipher = cipher.decodeTransportFields(),
    )
} catch (e: Throwable) {
    e.throwIfFatalOrCancellation()
    item
}

private fun BitwardenAccountCrypto.openSendItemCipher(
    item: BitwardenSend.Item,
    sealedData: JsonElement,
    accountId: String,
    sendKey: BitwardenSymmetricKey,
    fallbackDate: Instant,
): BitwardenCipher {
    // The server sends the document as a string of JSON, an object reads the same.
    val data = sendItemJson.decodeFromJsonElement(CipherDataSerializer, sealedData)
    require(data is SealedCipherDataEntity) { "The item of the send is not sealed." }
    val document = SealedCipherDocument.open(data, codec, sendKey)
    // What the item keeps outside of its document is not part of the copy.
    val shell = BitwardenCipher(
        accountId = accountId,
        cipherId = item.itemId.orEmpty(),
        revisionDate = item.itemRevisionDate ?: fallbackDate,
        createdDate = item.itemCreatedDate,
        service = BitwardenService(),
        name = null,
        notes = null,
        favorite = false,
        reprompt = BitwardenCipher.RepromptType.None,
        type = BitwardenCipher.Type.Login,
    )
    return CipherBlob.read(document, shell)
}

private val sendItemJson = Json {
    ignoreUnknownKeys = true
}
