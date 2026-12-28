@file:Suppress("ReturnCount") // A reader stops at the first thing it cannot read: the item is refused then.

package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

// A mailbox item, which one device leaves on the relay for another.
//
//     item = 0x01 ‖ Seal(receiver's sessionKey, "mailbox", acct ‖ from ‖ to, pad([ body, sig ]))
//     body = { 1 v, 2 acct, 3 from, 4 to, 5 removals, 6 statements, 7 entries, 8 payloads,
//              9 asks, 10 names, 11 boxes, 12 ends, 14 deviceAdds, 15 icons }
//     sig  = PSign(giver's device signing key, "sig/mailbox", body)
//
// Keys 5 to 12, 14 and 15 are the bundle a session carries too (Bundle.kt). A receiver checks the
// first byte, then the seal, then the layout and `acct`, `from` and `to`, then the signature.

/** The first byte of a mailbox item of format 1, in the clear. */
const val MAILBOX_FORMAT: Int = 1

/**
 * The largest signed object inside an item: padded to 229,376 bytes and
 * sealed, with the first byte, it is 230,993 bytes; one byte more pads to 262,144, and the item
 * would be larger than an object may be.
 */
const val MAILBOX_SIGNED_LIMIT: Int = 229_372

/** What the seal adds: `E`, `C` and the tag. */
internal const val SEAL_OVERHEAD = 1_616

private const val ITEM_ACCT = 2
private const val ITEM_FROM = 3
private const val ITEM_TO = 4
private val ITEM_FIELDS: Set<Int> = setOf(KEY_V, ITEM_ACCT, ITEM_FROM, ITEM_TO) + BUNDLE_FIELDS

/** `[body, sig]`: a mailbox item is signed once. */
private const val SIGNED_ELEMENTS = 2

private const val NAME = "Mailbox item"

/** What making an item gives. Making never throws for a size. */
sealed interface ItemMade {
    /** The item as it goes to the relay: its first byte and the seal. */
    class Made(val bytes: ByteArray) : ItemMade {
        override fun toString(): String = "Made(${bytes.size} bytes)"
    }

    /**
     * The signed object would be [signedSize] bytes, above [MAILBOX_SIGNED_LIMIT]: no such item
     * is made, and what it holds goes in smaller items or by session.
     */
    data class TooLarge(val signedSize: Int) : ItemMade
}

/**
 * What one step of opening an item gives. Each failure is told apart;
 * none throws. A reason names a field, never a value.
 */
sealed interface ItemRead<out T> {
    /** The step's value. */
    data class Ok<out T>(val value: T) : ItemRead<T>

    /**
     * The first byte names a format this build does not read: the item is of [format], and the
     * rest of it is not looked at. It is no error: a later build reads it.
     */
    data class OtherFormat(val format: Int) : ItemRead<Nothing>

    /** Larger than an object may be, whatever its first byte. */
    data object TooLarge : ItemRead<Nothing>

    /** The seal does not open with this device's session key under the context it expects. */
    data object SealDoesNotOpen : ItemRead<Nothing>

    /** No item at all, padding that is not the size for its length, or a layout that is not the item's. */
    data class Malformed(val reason: String) : ItemRead<Nothing>

    /** The body's [field], `acct`, `from` or `to`, is not the one the seal was opened for. */
    data class NotThisPair(val field: String) : ItemRead<Nothing>

    /** `sig` is not the giver's device's signature of the body. */
    data object BadSignature : ItemRead<Nothing>
}

/** [next] of the value; any other answer as it is. */
private inline fun <T, R> ItemRead<T>.then(next: (T) -> ItemRead<R>): ItemRead<R> = when (this) {
    is ItemRead.Ok -> next(value)
    is ItemRead.OtherFormat -> this
    ItemRead.TooLarge -> ItemRead.TooLarge
    ItemRead.SealDoesNotOpen -> ItemRead.SealDoesNotOpen
    is ItemRead.Malformed -> this
    is ItemRead.NotThisPair -> this
    ItemRead.BadSignature -> ItemRead.BadSignature
}

/**
 * An opened item whose layout and `acct`, `from` and `to` match the slot. Its signature
 * still needs checking against the giver's `deviceAdd` held when taking it.
 */
class UnsignedItem internal constructor(
    val acct: Id,
    val from: Id,
    val to: Id,
    val bundle: Bundle,
    internal val body: ByteArray,
    internal val signature: PublicBytes,
) {
    override fun toString(): String = "UnsignedItem(from=$from, to=$to)"
}

/** An item read and checked: [bundle], left by the device [from] for [to] in [acct]. */
data class MailboxItem(
    val acct: Id,
    val from: Id,
    val to: Id,
    val bundle: Bundle,
)

/**
 * Makes and opens mailbox items. It keeps nothing; a secret it is handed,
 * a signing key or a device's session keys, stays the caller's to wipe. [naming] places each
 * `deviceAdd` of a bundle once ([BundleNaming]): the format's, of [primitives], but in a test
 * whose objects are not the format's bytes.
 */
class MailboxItems(
    private val primitives: Primitives,
    private val naming: BundleNaming = BundleNaming.of(primitives),
) {
    /**
     * The item that the device [from] leaves the device [to] of [acct], holding [bundle]:
     * signed by [signer], the giver's device signing key, and sealed to [receiverSessionKey],
     * the `sessionKey` of the receiver's `deviceAdd`. [ItemMade.TooLarge] where the signed object
     * is larger than [MAILBOX_SIGNED_LIMIT].
     */
    fun make(
        acct: Id,
        from: Id,
        to: Id,
        bundle: Bundle,
        signer: PersonSigningKey,
        receiverSessionKey: PublicBytes,
    ): ItemMade {
        require(receiverSessionKey.size == SEALING_KEY_SIZE) { "A sessionKey is a public sealing key." }
        val body = body(acct, from, to, bundle, naming)
        val size = signedObjectSize(body.size, PERSON_SIGNATURE_SIZE)
        if (size > MAILBOX_SIGNED_LIMIT) return ItemMade.TooLarge(size)
        val padded = pad(signed(body, signer))
        val sealed = try {
            primitives.seal(receiverSessionKey, Labels.MAILBOX, context(acct, from, to), padded)
        } finally {
            padded.fill(0)
        }
        return ItemMade.Made(byteArrayOf(MAILBOX_FORMAT.toByte()) + sealed)
    }

    /** `[body, sig]` of an item, as it is padded and sealed. */
    internal fun signed(
        acct: Id,
        from: Id,
        to: Id,
        bundle: Bundle,
        signer: PersonSigningKey,
    ): ByteArray = signed(body(acct, from, to, bundle, naming), signer)

    private fun signed(
        body: ByteArray,
        signer: PersonSigningKey,
    ): ByteArray {
        val signature = primitives.signPerson(signer, Labels.SIG_MAILBOX, body)
        return signedObject(body, signature)
    }

    /**
     * Checks the size and format of [item], opens the seal for the expected slot, then reads
     * the signed object. Leave another format alone. The caller must still [check] the
     * signature with the giver's current key before taking anything.
     */
    fun open(
        item: ByteArray,
        keys: SealingKeys,
        acct: Id,
        from: Id,
        to: Id,
    ): ItemRead<UnsignedItem> {
        if (item.size > OBJECT_LIMIT) return ItemRead.TooLarge
        val format = item.firstOrNull()?.toInt()?.and(BYTE_MASK) ?: return ItemRead.Malformed("$NAME: no bytes")
        if (format != MAILBOX_FORMAT) return ItemRead.OtherFormat(format)
        val sealed = item.copyOfRange(1, item.size)
        val padded = primitives.open(keys, Labels.MAILBOX, context(acct, from, to), sealed)
            ?: return ItemRead.SealDoesNotOpen
        val signed = try {
            unpad(padded)
        } finally {
            padded.fill(0)
        } ?: return ItemRead.Malformed("$NAME: padding that is not the size for its length, or not zeros")
        return readSigned(signed, acct, from, to)
    }

    /** Read the whole layout before comparing the three signed ids with the seal's context. */
    internal fun readSigned(
        signed: ByteArray,
        acct: Id,
        from: Id,
        to: Id,
    ): ItemRead<UnsignedItem> {
        val decoded = decodeCbor(signed, OBJECT_LIMIT)
        val outer = ((decoded as? Decoded.Item)?.item as? CborList)?.items
        val body = (outer?.firstOrNull() as? CborBytes)?.value
        val signature = (outer?.getOrNull(1) as? CborBytes)?.value
        if (outer?.size != SIGNED_ELEMENTS || body == null || signature?.size != PERSON_SIGNATURE_SIZE) {
            return ItemRead.Malformed("$NAME: not [body, sig] with a signature of $PERSON_SIGNATURE_SIZE bytes")
        }
        val map = (decodeCbor(body, OBJECT_LIMIT) as? Decoded.Item)?.item
            ?: return ItemRead.Malformed("$NAME: the body is not one item of the encoding")
        val read = readLayout { findings -> readBody(findings, map, body, PublicBytes(signature)) }
        val unsigned = when (read) {
            is Read.Ok -> read.value

            // The item's own maps are the bundle's layout, which format 1 fixes: an even key there
            // refuses it (see the vector "an even key no build knows"). An object
            // inside the bundle that waits is its own reader's, and leaves the item as any other.
            Read.Waits -> return ItemRead.Malformed("$NAME: an even key this build does not know")

            is Read.Malformed -> return ItemRead.Malformed(read.reason)
        }
        return when {
            unsigned.acct != acct -> ItemRead.NotThisPair("acct")
            unsigned.from != from -> ItemRead.NotThisPair("from")
            unsigned.to != to -> ItemRead.NotThisPair("to")
            else -> ItemRead.Ok(unsigned)
        }
    }

    /**
     * Verify the signature under [giverSignKey], both keys of the giver's `deviceAdd`
     * that the caller holds.
     */
    fun check(
        item: UnsignedItem,
        giverSignKey: PersonPublicKey,
    ): ItemRead<MailboxItem> {
        if (!primitives.verifyPerson(giverSignKey, Labels.SIG_MAILBOX, item.body, item.signature)) {
            return ItemRead.BadSignature
        }
        return ItemRead.Ok(MailboxItem(item.acct, item.from, item.to, item.bundle))
    }

    /** Open and check an item when the caller already holds the giver's key. */
    @Suppress("LongParameterList") // The bytes, the keys, the three ids the seal names and the giver's key.
    fun openItem(
        item: ByteArray,
        keys: SealingKeys,
        acct: Id,
        from: Id,
        to: Id,
        giverSignKey: PersonPublicKey,
    ): ItemRead<MailboxItem> = open(item, keys, acct, from, to)
        .then { check(it, giverSignKey) }

    private fun readBody(
        findings: Findings,
        map: CborItem,
        body: ByteArray,
        signature: PublicBytes,
    ): UnsignedItem? {
        val fields = findings.fields(map, NAME, ITEM_FIELDS) ?: return null
        val version = fields.uint(KEY_V) ?: return null
        if (version != MAILBOX_FORMAT.toULong()) {
            return findings.malformed("$NAME: v is not the format of its first byte")
        }
        return UnsignedItem(
            acct = fields.id(ITEM_ACCT) ?: return null,
            from = fields.id(ITEM_FROM) ?: return null,
            to = fields.id(ITEM_TO) ?: return null,
            bundle = findings.readBundle(fields, NAME, naming) ?: return null,
            body = body,
            signature = signature,
        )
    }

    companion object {
        /**
         * The size of the signed object of an item of [bundle], exactly as [make] writes it: what
         * the caller fits a bundle to, each `deviceAdd` counted once. It needs no key: a signature
         * has one size, and the order of `deviceAdds` does not change it.
         */
        fun signedSize(
            acct: Id,
            from: Id,
            to: Id,
            bundle: Bundle,
        ): Int = signedObjectSize(body(acct, from, to, bundle, naming = null).size, PERSON_SIGNATURE_SIZE)

        /** The size of an item as sealed, its first byte included, of a signed object of [signedSize] bytes. */
        fun sealedSize(signedSize: Int): Int = 1 + SEAL_OVERHEAD + paddedSize(signedSize)

        private fun body(
            acct: Id,
            from: Id,
            to: Id,
            bundle: Bundle,
            naming: BundleNaming?,
        ): ByteArray {
            require(listOf(acct, from, to).all { it.toByteArray().size == ID_SIZE }) { "An id is 32 bytes." }
            return encodeCbor(
                cborMap(
                    KEY_V to CborUInt(MAILBOX_FORMAT.toULong()),
                    ITEM_ACCT to acct.cbor(),
                    ITEM_FROM to from.cbor(),
                    ITEM_TO to to.cbor(),
                    *bundle.toFields(naming).toTypedArray(),
                ),
            )
        }

        /** The seal's context: acct ‖ from ‖ to. */
        private fun context(
            acct: Id,
            from: Id,
            to: Id,
        ): ByteArray = acct.toByteArray() + from.toByteArray() + to.toByteArray()

        private const val BYTE_MASK = 0xff
    }
}
