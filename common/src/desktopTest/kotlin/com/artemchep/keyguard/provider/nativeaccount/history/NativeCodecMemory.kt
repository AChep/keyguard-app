package com.artemchep.keyguard.provider.nativeaccount.history

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleEntry
import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountPrefixedSha256
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.write.EntryWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Finished
import com.artemchep.keyguard.feature.nativeaccount.write.PlannedChange
import com.artemchep.keyguard.feature.nativeaccount.write.PlannedPath
import com.artemchep.keyguard.feature.nativeaccount.write.WriteKey
import com.artemchep.keyguard.feature.nativeaccount.write.WriteValue
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeSigningKey
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** TEST ONLY: one stored statement as a load reads it: its bytes and its recorded signature checks. */
internal class StoredStatement(
    val bytes: ByteArray,
    val personSigned: Boolean,
    val deviceSigned: Boolean,
)

/** TEST ONLY: every statement row of [device]'s account, read once into memory, in the order a load reads them. */
internal fun storedStatements(device: SyncDevice): List<StoredStatement> = device.locked { database ->
    val accountId = NativeAccountStore(database, device.token, device.primitives).accountId
    database.nativeStatementQueries.getByAccountId(accountId).executeAsList().mapNotNull { row ->
        row.bytes?.let { StoredStatement(it, row.personSigned == 1L, row.deviceSigned == 1L) }
    }
}

/**
 * TEST ONLY: the calls a [NativeAccountCrypto] gets, by function, and the bytes handed to its
 * hashes: each call into it is one call of the native library.
 */
internal class CryptoCalls {
    private val calls = ConcurrentHashMap<String, AtomicLong>()
    private val hashed = AtomicLong()

    /** [inner], counted here, with each interface of the module's that it implements. */
    fun crypto(inner: NativeAccountCrypto): NativeAccountCrypto = Proxy.newProxyInstance(
        NativeAccountCrypto::class.java.classLoader,
        listOf(NativeAccountCrypto::class.java, NativeAccountPrefixedSha256::class.java)
            .filter { it.isInstance(inner) }
            .toTypedArray(),
    ) { _, method, args ->
        calls.getOrPut(method.name) { AtomicLong() }.incrementAndGet()
        if (method.name.startsWith("sha256")) {
            hashed.addAndGet(args.orEmpty().filterIsInstance<ByteArray>().sumOf { it.size.toLong() })
        }
        try {
            method.invoke(inner, *args.orEmpty())
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    } as NativeAccountCrypto

    fun reset() {
        calls.clear()
        hashed.set(0)
    }

    /** The calls since [reset], by function, and the bytes hashed. */
    fun describe(): String {
        val each = calls.entries.sortedBy { it.key }
            .joinToString { (name, count) -> "$name ${"%,d".format(count.get())}" }
        val total = calls.values.sumOf { it.get() }
        return "native calls ${"%,d".format(total)} ($each), ${hashed.get().bytes()} handed to hashes"
    }
}

/**
 * TEST ONLY: a bundle of [rows] entry rows of [device]'s own chain, each with the `deviceAdd`
 * of [device], one instance for all, as the giver's slice caches it (`NativeHanding.bytesOf`).
 * The headers are made here, under a key of a collection made up for them: what the bundle's
 * reading needs of them is their `dev`.
 */
internal fun deviceAddBundle(
    device: SyncDevice,
    rows: Int,
): Bundle {
    val primitives = device.primitives
    val (held, addBytes) = device.locked { database ->
        val store = NativeAccountStore(database, device.token, primitives)
        val held = store.statements()
        held to checkNotNull(store.statementBytes(checkNotNull(held.device)))
    }
    val add = PublicBytes(addBytes)
    val seed = ByteArray(KEY_BYTES) { 7 }
    val signKey = PublicBytes(testNativeCrypto.ed25519PublicKey(seed))
    val keys = CollectionKeys(primitives)
    val secret = ByteArray(KEY_BYTES) { 9 }
    val collection = Id.of(ByteArray(KEY_BYTES) { 5 })
    val keyId = keys.keyId(collection, keys.commitment(secret), emptyList())
    val writer = EntryWriter(primitives)
    val signer = nativeSigningKey(seed)
    var prev: Id? = null
    val headers = (0 until rows).map { index ->
        val change = PlannedChange(
            account = held.account.host,
            device = checkNotNull(held.device),
            deviceSignKey = signKey,
            auth = collection,
            collection = collection,
            key = KeyRef.OfCollection(keyId),
            keyAfter = emptySet(),
            prev = prev,
            item = Id.of(ByteArray(ITEM_BYTES) { (index shr (it % Int.SIZE_BYTES * Byte.SIZE_BITS)).toByte() }),
            time = index.toULong(),
            paths = listOf(PlannedPath(FieldPath("/name"), deletes = false, names = emptyList())),
        )
        val values = listOf(WriteValue(FieldPath("/name"), "\"note $index\""))
        val written = writer.finish(change, values, WriteKey.OfCollection(secret), signer) as Finished.Written
        prev = written.last
        PublicBytes(written.entries.single().header)
    }
    return Bundle(entries = headers.map { BundleEntry(header = it, deviceAdd = add) })
}

private const val KEY_BYTES = 32
private const val ITEM_BYTES = 16
