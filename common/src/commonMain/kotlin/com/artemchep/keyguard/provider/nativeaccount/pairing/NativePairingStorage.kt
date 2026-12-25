package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.service.staging.SpoolLimits
import com.artemchep.keyguard.common.service.staging.StagingPurpose
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.pair.PAIRING_STATEMENTS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingSnapshot
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingStorage
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.util.io.spool.ByteSnapshotReader
import com.artemchep.keyguard.util.io.spool.RandomAccessByteSnapshot
import kotlinx.io.IOException

/** All attempts end at room close. Neither the scratch handle nor its keys enter the vault. */
internal class NativePairingStages(
    private val factory: StagingSpoolFactory,
    private val checkActive: () -> Unit,
) : AutoCloseable {
    private val opened = mutableListOf<NativePairingStorage>()

    fun create(): NativePairingStorage = NativePairingStorage(factory, checkActive).also(opened::add)

    /** Invitations and recovery request fresh history later, after the user has confirmed. */
    fun initial(
        store: NativeAccountStore,
        purpose: PairingPurpose,
    ): List<ByteArray> {
        if (purpose == PairingPurpose.AddDevice) return statements(store)
        requireComplete(store)
        val held = store.statements().statements
        return listOfNotNull(
            store.statementBytes(store.account.host),
            store.device?.takeIf { it in held }?.let(store::statementBytes),
        )
    }

    fun statements(store: NativeAccountStore): PairingSnapshot {
        requireComplete(store)
        val output = create()
        store.forEachKeptStatement(output::append)
        return output.seal()
    }

    private fun requireComplete(store: NativeAccountStore) {
        if (store.giverState().state.pendingCuts.isNotEmpty()) {
            throw NativePairingException(NativePairingException.Reason.HISTORY_INCOMPLETE)
        }
    }

    fun boxes(
        database: Database,
        accountId: String,
    ): PairingSnapshot {
        val output = create()
        database.nativeBoxQueries.getPairingRows(accountId) { _, bytes ->
            output.append(bytes)
        }.executeAsList()
        return output.seal()
    }

    override fun close() {
        // A close error on one spill must not leak any remaining spills.
        val last = opened.removeLastOrNull() ?: return
        last.use { close() }
    }
}

/** One pairing budget, with a private encrypted spill and only the object boundaries kept in memory. */
internal class NativePairingStorage(
    factory: StagingSpoolFactory,
    private val checkActive: () -> Unit,
) : PairingStorage,
    AutoCloseable {
    private val writer = factory.create(
        purpose = StagingPurpose.NativePairing,
        limits = SpoolLimits(MEMORY_LIMIT, PAIRING_STATEMENTS_LIMIT.toLong()),
        checkCancellation = checkActive,
        limitExceeded = { IOException("Pairing storage limit exceeded") },
    )
    private val sink by lazy { writer.sink() }
    private val offsets = mutableListOf(0)
    private var snapshot: RandomAccessByteSnapshot? = null
    private var reader: ByteSnapshotReader? = null

    override fun append(bytes: PublicBytes) = append(bytes.toByteArray())

    fun append(bytes: ByteArray) {
        check(snapshot == null)
        checkActive()
        sink.write(bytes)
        offsets += offsets.last() + bytes.size
    }

    override fun seal(): PairingSnapshot {
        check(snapshot == null)
        sink.close()
        val sealed = writer.seal() as RandomAccessByteSnapshot
        snapshot = sealed
        val cursor = sealed.openReader()
        reader = cursor
        return object : PairingSnapshot() {
            override val size: Int = offsets.size - 1

            override fun length(index: Int): Int = offsets[index + 1] - offsets[index]

            override fun get(index: Int): ByteArray {
                checkActive()
                val bytes = ByteArray(length(index))
                check(cursor.readAt(offsets[index].toLong(), bytes) == bytes.size)
                return bytes
            }
        }
    }

    override fun close() {
        writer.use { snapshot.use { reader?.close() } }
    }

    private companion object {
        const val MEMORY_LIMIT = 256L * 1024
    }
}
