package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail

const val TEST_PREFIX = "kg-test/v1/"

/** What every layout test shares: the fake cryptography, ids, keys, and ways to change bytes. */
class CodecFixture(seed: Int = 1) {
    val crypto = FakeCrypto(seed)
    val primitives = Primitives(crypto)
    val statements = Statements(primitives)
    val entries = Entries(primitives)
    val keys = CollectionKeys(primitives)
    val signatures = Signatures(primitives)

    val personSeed = bytes(1, 32)
    val person = crypto.personKey(primitives, personSeed)
    val personSignKey = PublicBytes(crypto.ed25519PublicKey(personSeed))
    val personPqSignKey = pqSignKeyOf(primitives, personSeed)
    val personPublicKey = PersonPublicKey(personSignKey, personPqSignKey)
    val sealingSecret = bytes(2, 32)
    val sealing = SealingKeys.of(primitives, sealingSecret)

    val deviceSeed = bytes(3, 32)
    val device = crypto.signingKey(deviceSeed)

    /** The device's key for the `deviceSig` of its `deviceAdd`: `PSign` by its two keys. */
    val deviceKey = crypto.deviceKey(primitives, deviceSeed)
    val deviceSignKey = PublicBytes(crypto.ed25519PublicKey(deviceSeed))
    val devicePqSignKey = devicePqSignKeyOf(primitives, deviceSeed)
    val devicePublicKey = PersonPublicKey(deviceSignKey, devicePqSignKey)
    val sessionKey = SealingKeys.of(primitives, bytes(4, 32)).publicKey
}

/**
 * A [BundleNaming] for a test whose objects are not the format's bytes: a `deviceAdd`'s id is
 * what [ids] gives, the format's hash of its bytes by default, and a header names the
 * `deviceAdd` [names] gives it, or none; one of [later] has a `v` above 1.
 */
class TableNaming(
    private val ids: BundleNaming,
    private val names: Map<PublicBytes, PublicBytes> = emptyMap(),
    private val later: Set<PublicBytes> = emptySet(),
) : BundleNaming {
    constructor(
        primitives: Primitives,
        names: Map<PublicBytes, PublicBytes> = emptyMap(),
        later: Set<PublicBytes> = emptySet(),
    ) : this(BundleNaming.of(primitives), names, later)

    override fun deviceAddId(deviceAdd: PublicBytes): Id = ids.deviceAddId(deviceAdd)

    override fun headerNames(header: PublicBytes): HeaderNames = when (header) {
        in later -> HeaderNames.Later
        else -> names[header]?.let { HeaderNames.DeviceAdd(deviceAddId(it)) } ?: HeaderNames.None
    }

    /** These names, and those of [bundle]'s rows: each of its headers names the `deviceAdd` it comes with. */
    fun with(bundle: Bundle): TableNaming {
        val more = bundle.entries.flatMap { row ->
            listOfNotNull(row.deviceAdd?.let { row.header to it }) +
                row.named.mapNotNull { named -> named.deviceAdd?.let { named.header to it } }
        }
        return TableNaming(ids, names + more, later)
    }
}

fun id(n: Int): Id = Id.of(ByteArray(32) { (n * 7 + it).toByte() })

fun itemId(n: Int): Id = Id.of(ByteArray(16) { (n * 5 + it).toByte() })

fun bytes(
    n: Int,
    size: Int,
): ByteArray = ByteArray(size) { (n * 3 + it).toByte() }

fun publicBytes(
    n: Int,
    size: Int,
): PublicBytes = PublicBytes(bytes(n, size))

fun <T> Read<T>.ok(): T = when (this) {
    is Read.Ok -> value
    Read.Waits -> fail("waits")
    is Read.Malformed -> fail("malformed: $reason")
}

fun Read<*>.assertWaits() {
    assertEquals(Read.Waits, this)
}

fun Read<*>.assertMalformed() {
    assertIs<Read.Malformed>(this)
}

fun hex(text: String): ByteArray = text.hexToByteArray()

/** The item of [bytes], which must decode. */
fun item(bytes: ByteArray): CborItem = (decodeCbor(bytes) as? Decoded.Item)?.item ?: fail("does not decode")

/**
 * A signed object made of [bytes] with its body changed by [change], and its signatures kept
 * as they are: for reading, which checks no signature.
 */
fun changeBody(
    bytes: ByteArray,
    change: (MutableMap<ULong, CborItem>) -> Unit,
): ByteArray {
    val outer = item(bytes) as CborList
    val body = item((outer.items.first() as CborBytes).value) as CborMap
    val changed = body.entries.toMutableMap().also(change)
    return encodeCbor(CborList(listOf(CborBytes(encodeCbor(CborMap(changed)))) + outer.items.drop(1)))
}

/** A map item [at] the path of map keys and list indexes in [item], changed by [change]. */
fun changeAt(
    item: CborItem,
    at: List<Int>,
    change: (MutableMap<ULong, CborItem>) -> Unit,
): CborItem {
    if (at.isEmpty()) return CborMap((item as CborMap).entries.toMutableMap().also(change))
    return when (item) {
        is CborMap -> CborMap(
            item.entries.toMutableMap().also { map ->
                val key = at.first().toULong()
                map[key] = changeAt(map.getValue(key), at.drop(1), change)
            },
        )

        is CborList -> CborList(
            item.items.toMutableList().also { list ->
                list[at.first()] = changeAt(list[at.first()], at.drop(1), change)
            },
        )

        else -> fail("no map or list at $at")
    }
}

/** The signed object [bytes] with the outer list changed by [change]. */
fun changeOuter(
    bytes: ByteArray,
    change: (MutableList<CborItem>) -> Unit,
): ByteArray = encodeCbor(CborList((item(bytes) as CborList).items.toMutableList().also(change)))

fun assertBytes(
    expected: ByteArray,
    actual: ByteArray,
) {
    assertContentEquals(expected, actual)
}

/** Writes over [bytes], the input of a read that is done: nothing read of them may change. */
fun overwrite(bytes: ByteArray) {
    bytes.fill(0x5A)
}
