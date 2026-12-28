package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.write.REMOVAL_LIMIT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A mailbox item made, and opened step by step. */
class MailboxItemsTest {
    private val fixture = CodecFixture()
    private val receiver = SealingKeys.of(fixture.primitives, bytes(20, 32))
    private val other = SealingKeys.of(fixture.primitives, bytes(21, 32))
    private val acct = id(1)
    private val from = id(2)
    private val to = id(3)

    private val bundle = Bundle(
        removals = mapOf(id(10) to listOf(id(11), id(12))),
        statements = listOf(publicBytes(6, 1_790)),
        entries = listOf(
            BundleEntry(
                header = publicBytes(1, 400),
                payload = publicBytes(2, 300),
                deviceAdd = publicBytes(3, 1_890),
                named = listOf(NamedHeader(publicBytes(4, 400), publicBytes(5, 1_890))),
            ),
        ),
        ends = endsOf(mapOf(id(10) to listOf(id(13))), mapOf(ChainId(id(14), id(15)) to listOf(id(16)))),
    )

    /** The objects here are not the format's bytes: each header names the `deviceAdd` it comes with. */
    private val items = MailboxItems(fixture.primitives, TableNaming(fixture.primitives).with(bundle))

    private fun made(bundle: Bundle = this.bundle): ByteArray =
        assertIs<ItemMade.Made>(items.make(acct, from, to, bundle, fixture.deviceKey, receiver.publicKey)).bytes

    @Test
    fun `a maximum size removal or settings still fits a hybrid signed letter`() {
        val letter = Bundle(statements = listOf(publicBytes(1, REMOVAL_LIMIT)))
        val size = MailboxItems.signedSize(acct, from, to, letter)
        assertTrue(size <= MAILBOX_SIGNED_LIMIT)
        assertTrue(MailboxItems.sealedSize(size) <= OBJECT_LIMIT)
    }

    @Test
    fun `an item is made and opened step by step to the same bundle`() {
        val bytes = made()
        assertEquals(MAILBOX_FORMAT.toByte(), bytes.first())
        assertEquals(MailboxItems.sealedSize(MailboxItems.signedSize(acct, from, to, bundle)), bytes.size)
        val opened = items.open(bytes, receiver, acct, from, to)
        val unsigned = assertIs<ItemRead.Ok<UnsignedItem>>(opened).value
        assertEquals(from, unsigned.from)
        val item = assertIs<ItemRead.Ok<MailboxItem>>(items.check(unsigned, fixture.devicePublicKey)).value
        assertEquals(MailboxItem(acct, from, to, bundle), item)
        val whole = items.openItem(bytes, receiver, acct, from, to, fixture.devicePublicKey)
        assertEquals(item, assertIs<ItemRead.Ok<MailboxItem>>(whole).value)
    }

    @Test
    fun `making an item reads its statements once for sizing and signing`() {
        var reads = 0
        val statements = object : AbstractList<PublicBytes>() {
            override val size = 1
            override fun get(index: Int): PublicBytes = bundle.statements[index].also { reads++ }
        }
        made(bundle.copy(statements = statements))
        assertEquals(1, reads)
    }

    @Test
    fun `mailbox sizing counts each deviceAdd once and signing puts them in id order`() {
        val naming = TableNaming(fixture.primitives)
        val adds = listOf(publicBytes(6, 1_890), publicBytes(7, 1_920)).sortedBy(naming::deviceAddId)
        val rows = listOf(
            BundleEntry(publicBytes(1, 400), deviceAdd = adds.last()),
            BundleEntry(publicBytes(2, 400), deviceAdd = adds.first()),
            BundleEntry(publicBytes(3, 400), deviceAdd = adds.last()),
        )
        val value = Bundle(entries = rows)
        val codec = MailboxItems(fixture.primitives, naming.with(value))
        val size = MailboxItems.signedSize(acct, from, to, value)
        val made = codec.make(acct, from, to, value, fixture.deviceKey, receiver.publicKey)
        val bytes = assertIs<ItemMade.Made>(made).bytes
        val opened = assertIs<ItemRead.Ok<UnsignedItem>>(codec.open(bytes, receiver, acct, from, to)).value
        val fields = assertIs<CborMap>(item(opened.body))
        assertEquals(CborList(adds.map { it.cbor() }), fields.entries[BUNDLE_DEVICE_ADDS.toULong()])
        assertEquals(size, codec.signed(acct, from, to, value, fixture.deviceKey).size)
        val checked = assertIs<ItemRead.Ok<MailboxItem>>(codec.check(opened, fixture.devicePublicKey)).value
        assertEquals(value, checked.bundle)
    }

    @Test
    fun `each step tells its failure apart`() {
        val bytes = made()
        val sign = fixture.devicePublicKey
        fun read(item: ByteArray) = items.openItem(item, receiver, acct, from, to, sign)
        assertEquals(ItemRead.Malformed("Mailbox item: no bytes"), read(byteArrayOf()))
        assertEquals(ItemRead.OtherFormat(255), read(byteArrayOf(-1)))
        assertEquals(ItemRead.TooLarge, read(ByteArray(OBJECT_LIMIT + 1).also { it[0] = 2 }))
        assertEquals(ItemRead.SealDoesNotOpen, read(byteArrayOf(MAILBOX_FORMAT.toByte())))
        assertEquals(ItemRead.SealDoesNotOpen, items.openItem(bytes, other, acct, from, to, sign))
        assertEquals(ItemRead.SealDoesNotOpen, items.openItem(bytes, receiver, acct, id(9), to, sign))
        assertEquals(ItemRead.BadSignature, items.openItem(bytes, receiver, acct, from, to, fixture.personPublicKey))
    }

    @Test
    fun `each signed identity must match the seal before the signature is checked`() {
        val context = acct.toByteArray() + from.toByteArray() + to.toByteArray()
        listOf("acct", "from", "to").forEach { field ->
            val signed = when (field) {
                "acct" -> items.signed(id(9), from, to, bundle, fixture.deviceKey)
                "from" -> items.signed(acct, id(9), to, bundle, fixture.deviceKey)
                else -> items.signed(acct, from, id(9), bundle, fixture.deviceKey)
            }
            val seal = fixture.primitives.seal(receiver.publicKey, Labels.MAILBOX, context, pad(signed))
            val bytes = byteArrayOf(MAILBOX_FORMAT.toByte()) + seal
            // The wrong signing key would also fail if the signature were checked first.
            val answer = items.openItem(bytes, receiver, acct, from, to, fixture.personPublicKey)
            assertEquals(ItemRead.NotThisPair(field), answer)
        }
    }

    @Test
    fun `a reader refuses what it refuses in a session's bundle`() {
        val good = items.signed(acct, from, to, Bundle(names = listOf(publicBytes(1, 30))), fixture.deviceKey)
        val (body, _) = (decodeCbor(good) as Decoded.Item).item.let { (it as CborList).items }
        val map = (decodeCbor((body as CborBytes).value) as Decoded.Item).item as CborMap
        val signature = CborBytes(ByteArray(PERSON_SIGNATURE_SIZE))
        fun with(vararg change: Pair<Int, CborItem>): ItemRead<UnsignedItem> {
            val changed = CborMap(map.entries + change.associate { (key, item) -> key.toULong() to item })
            val bytes = encodeCbor(CborList(listOf(CborBytes(encodeCbor(changed)), signature)))
            return items.readSigned(bytes, acct, from, to)
        }
        // Key 16 is unknown and required. Key 14 carries the bundle's `deviceAdds`.
        assertIs<ItemRead.Malformed>(with(16 to CborUInt(1u)))
        // A malformed layout takes precedence over the wrong account.
        assertIs<ItemRead.Malformed>(with(2 to id(9).cbor(), 16 to CborUInt(1u)))
        assertIs<ItemRead.Malformed>(with(14 to CborList(emptyList())))
        // A deviceAdd that no header names.
        assertIs<ItemRead.Malformed>(with(14 to CborList(listOf(publicBytes(3, 1_890).cbor()))))
        assertIs<ItemRead.Malformed>(with(1 to CborUInt(2u)))
        assertIs<ItemRead.Malformed>(with(12 to CborMap(emptyMap())))
        assertIs<ItemRead.Malformed>(with(6 to CborList(emptyList())))
        val unknown = CborList(listOf(CborUInt(4u), id(2).cbor()))
        val known = CborList(listOf(CborUInt(3u), id(1).cbor()))
        val mixed = assertIs<ItemRead.Ok<UnsignedItem>>(with(9 to CborList(listOf(unknown, known)))).value
        assertEquals(listOf(Ask(AskKind.Statement, id(1))), mixed.bundle.asks)
        assertEquals(listOf(publicBytes(1, 30)), mixed.bundle.names)
        assertIs<ItemRead.Malformed>(with(9 to CborList(listOf(CborList(unknown.items.take(1))))))
        val short = CborList(listOf(CborUInt(3u), publicBytes(1, 31).cbor()))
        assertIs<ItemRead.Malformed>(with(9 to CborList(listOf(short))))
        assertIs<ItemRead.Ok<UnsignedItem>>(with(9 to CborList(listOf(CborList(listOf(CborUInt(3u), id(1).cbor()))))))
        assertIs<ItemRead.Malformed>(with(5 to CborList(listOf(CborList(listOf(id(1).cbor(), CborList(emptyList())))))))
        assertIs<ItemRead.Ok<UnsignedItem>>(with(15 to CborList(listOf(publicBytes(1, 76).cbor()))))
        // An odd key no build knows is ignored.
        assertIs<ItemRead.Ok<UnsignedItem>>(with(13 to CborBool(true)))
        val twice = encodeCbor(CborList(listOf(body, signature, signature)))
        assertIs<ItemRead.Malformed>(items.readSigned(twice, acct, from, to))
    }

    @Test
    fun `an item one byte larger than the limit is not made and making does not throw for it`() {
        fun sized(length: Int) = Bundle(statements = listOf(publicBytes(1, length)))
        val beyond = MailboxItems.signedSize(acct, from, to, sized(MAILBOX_SIGNED_LIMIT)) - MAILBOX_SIGNED_LIMIT
        val length = MAILBOX_SIGNED_LIMIT - beyond
        assertEquals(MAILBOX_SIGNED_LIMIT, MailboxItems.signedSize(acct, from, to, sized(length)))
        val bytes = made(sized(length))
        assertEquals(MailboxItems.sealedSize(MAILBOX_SIGNED_LIMIT), bytes.size)
        assertTrue(bytes.size <= OBJECT_LIMIT)
        val never = PersonSigningKey { error("An oversized item must be refused before signing.") }
        val over = items.make(acct, from, to, sized(length + 1), never, receiver.publicKey)
        assertEquals(ItemMade.TooLarge(MAILBOX_SIGNED_LIMIT + 1), over)
        assertTrue(MailboxItems.sealedSize(MAILBOX_SIGNED_LIMIT + 1) > OBJECT_LIMIT)
    }
}
