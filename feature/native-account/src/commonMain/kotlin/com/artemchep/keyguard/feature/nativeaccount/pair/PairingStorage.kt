package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes

/**
 * One ordered set of original objects. The caller keeps the storage open through installation,
 * then discards it on every exit. Only validated batches reach [append].
 */
interface PairingStorage {
    fun append(bytes: PublicBytes)

    /** Seal once. The result is immutable until the caller closes the storage. */
    fun seal(): PairingSnapshot
}

/** Indexed original bytes. Each read returns a fresh array. Planning only needs the lengths. */
abstract class PairingSnapshot : AbstractList<ByteArray>() {
    abstract fun length(index: Int): Int

    internal fun view(): List<PublicBytes> = SnapshotView(this)
}

private class SnapshotView(val snapshot: PairingSnapshot) : AbstractList<PublicBytes>() {
    override val size: Int get() = snapshot.size

    override fun get(index: Int): PublicBytes = PublicBytes.owning(snapshot[index])
}

internal fun List<ByteArray>.freeze(): List<PublicBytes> = if (this is PairingSnapshot) view() else map(::PublicBytes)

/** Read the frozen bytes on demand. A sealed snapshot already returns a fresh array per read. */
internal fun List<PublicBytes>.originals(): List<ByteArray> =
    if (this is SnapshotView) snapshot else indexed(size) { get(it).toByteArray() }

internal fun List<PublicBytes>.lengthAt(index: Int) =
    if (this is SnapshotView) snapshot.length(index) else get(index).size

/** An immutable, indexed projection. Does not cache decoded objects or encoded messages. */
internal fun <T> indexed(
    count: Int,
    load: (Int) -> T,
): List<T> = object : AbstractList<T>() {
    override val size: Int = count

    override fun get(index: Int): T {
        if (index !in indices) throw IndexOutOfBoundsException("Pairing record outside its batch")
        return load(index)
    }
}
