package com.artemchep.keyguard.provider.nativeaccount.keep

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.io.encoding.Base64

/** The bytes of a row's id: a UUID's. */
private const val ROW_ID_SIZE = 16

/** The bytes of the key the ids are worked out under. */
private const val KEY_SIZE = 32

/**
 * The ids of a kept copy's rows: worked out from the collection's id
 * and each item's, so that a collection the device reads again and its kept copy both show, and
 * a `purge` that arrives later takes away a row of the first and none of the second. Each is a
 * UUID, 16 bytes of a KDF under a key only this device has: one worked out from the device's own
 * session secret, which its token keeps with the account (the person's sealing secret where the
 * vault was put back without the device's keys). So nobody else can work an id out, and nobody
 * who writes an item can give it the id of a copy's row; a rebuild works out the same ids. The
 * ids are local, never signed and never handed to another device. A row of a collection the
 * device reads has the collection's id in hexadecimal, never a UUID, so the two cannot meet.
 *
 * Each row has ids to try in order, by [attempt]: the rows take the first that no other row
 * holds, and the table that maps a copy's rows keeps the one taken.
 */
class NativeKeptIds private constructor(
    private val primitives: Primitives,
    private val key: ByteArray,
) {
    companion object {
        private const val LABEL_KEY = "app/kept-copy/key"
        private const val LABEL_COLLECTION = "app/kept-copy/collection"
        private const val LABEL_ITEM = "app/kept-copy/item"
        private const val LABEL_ATTACHMENT = "app/kept-copy/attachment"

        /** The ids of the kept copies of [token]'s account on this device. */
        fun of(
            primitives: Primitives,
            token: NativeAccountToken,
        ): NativeKeptIds {
            val secret = Base64.decode(
                (token.deviceKeys as? NativeAccountToken.DeviceKeys.InVault)?.sessionSecret ?: token.sealingSecret,
            )
            return try {
                NativeKeptIds(primitives, primitives.kdf(secret, LABEL_KEY, token.id.encodeToByteArray(), KEY_SIZE))
            } finally {
                secret.fill(0)
            }
        }
    }

    /** The id of the `collection` row of the kept copy of [collection]: the one to try at [attempt]. */
    fun collection(
        collection: Id,
        attempt: Int = 0,
    ): String = uuid(LABEL_COLLECTION, collection.toByteArray(), attempt)

    /** The id of the `cipher` row of [item] of the kept copy of [collection]: the one to try at [attempt]. */
    fun item(
        collection: Id,
        item: Id,
        attempt: Int = 0,
    ): String = uuid(LABEL_ITEM, collection.toByteArray() + item.toByteArray(), attempt)

    /**
     * The id of the attachment [attachment] of [item] of the kept copy of [collection] (its
     * attachments have ids of their own, so that an export holds both files). It names an element
     * inside its row, never a row.
     */
    fun attachment(
        collection: Id,
        item: Id,
        attachment: String,
    ): String = uuid(
        LABEL_ATTACHMENT,
        collection.toByteArray() + item.toByteArray() + attachment.encodeToByteArray(),
        attempt = 0,
    )

    private fun uuid(
        label: String,
        data: ByteArray,
        attempt: Int,
    ): String {
        val context = data + byteArrayOf(
            (attempt ushr 24).toByte(),
            (attempt ushr 16).toByte(),
            (attempt ushr 8).toByte(),
            attempt.toByte(),
        )
        return ItemIds.text(Id.of(primitives.kdf(key, label, context, ROW_ID_SIZE)))
    }
}
