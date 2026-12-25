package com.artemchep.keyguard.provider.nativeaccount.host

import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.SealingSources
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore

/**
 * What the device hands the host's writer for what it seals (`write.SealingSources`), from the
 * account's tables inside the caller's transaction: the bytes of the statement that made a
 * person, the keys whose secret `nativeKey` stores, and each secret. Every secret it hands out
 * stays its own and is wiped by [close], on every way out of the command.
 */
internal class NativeSealingSources(private val store: NativeAccountStore) :
    SealingSources,
    AutoCloseable {
    /** Every secret handed out so far: the writer copies each, and these are wiped by [close]. */
    private val handed = mutableListOf<ByteArray>()

    override fun personStatement(person: Id): ByteArray? = store.statementBytes(person)

    /** Asked again for each statement: a statement taken in the same command may have stored a key. */
    override fun keysWithSecret(): Set<CollectionKey> = store.storedKeys()

    override fun keySecret(key: CollectionKey): ByteArray? = store.keySecret(key.collection, key.key)
        ?.also { handed += it }

    override fun close() {
        handed.forEach { it.fill(0) }
        handed.clear()
    }

    override fun toString(): String = "NativeSealingSources"
}
