package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.feature.sharing.WebManifest
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.Source
import kotlinx.io.buffered

/** One editor can borrow a live result. Only this opaque handle goes into navigation. */
class ItemReceiveReview internal constructor(
    private val owner: ItemReceive,
    internal val receiverScreenId: String?,
) : AutoCloseable {
    private val lock = SynchronizedObject()
    private var revoked = false

    internal val state get() = owner.state
    internal val canSave get() = owner.canSave
    internal val attached get() = owner.review.value === this
    internal val live get() = attached && owner.isLive

    internal fun manifest(): WebManifest? = if (attached) owner.current()?.manifest else null

    // Encryption and database writes run off the main thread. Drain any active read
    // before the receiver wipes its bytes, and never hand the writer a whole-file copy.
    internal fun revoke() = synchronized(lock) {
        revoked = true
    }

    internal fun checkCanSave() = synchronized(lock) { checkActive() }

    private fun checkActive() {
        check(!revoked && owner.isLive && canSave.value)
    }

    internal suspend fun open(index: Int): Source = withContext(Dispatchers.Main.immediate) {
        checkCanSave()
        val bytes = checkNotNull(owner.current()).files[index]
        object : RawSource {
            private var offset = 0

            override fun readAtMostTo(
                sink: Buffer,
                byteCount: Long,
            ): Long = synchronized(lock) {
                require(byteCount >= 0)
                checkActive()
                if (byteCount == 0L) return@synchronized 0L
                if (offset == bytes.size) return@synchronized -1L
                val count = minOf(byteCount, (bytes.size - offset).toLong()).toInt()
                sink.write(bytes, offset, offset + count)
                offset += count
                count.toLong()
            }

            override fun close() = Unit
        }.buffered()
    }

    internal fun saved() {
        if (attached) {
            close()
            owner.saved = true
            owner.close()
        }
    }

    override fun close() {
        revoke()
        if (attached) owner.review.value = null
    }
}

/** Main-confined, like the receiver. A cancelled review returns to the same received item. */
fun ItemReceive.beginReview(receiverScreenId: String? = null): ItemReceiveReview? {
    if (review.value != null || !canSave.value || current() == null) return null
    mask()
    return ItemReceiveReview(this, receiverScreenId).also { review.value = it }
}
