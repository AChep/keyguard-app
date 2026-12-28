package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeKeptPeersListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/**
 * One showing device registers this listener before preparation. Under the vault lock it
 * starts watching the new device (add), the host device and new person (invite), or the
 * helping device and its person (recovery). Recovery watches the entire pairing job. A
 * reading device registers one as it installs the account, for its [drain] only.
 */
internal class NativePairingGuard(private val accountId: String) : NativeKeptPeersListener {
    @Volatile
    var device: Id? = null
        private set

    @Volatile
    var person: Id? = null
        private set

    @Volatile
    var removed = false
        private set

    /**
     * This build is below the account's minimum: a `settings` taken while
     * it ran ([belowMinimum]), or the state read before a send said so ([markTooOld]).
     */
    @Volatile
    var tooOld = false
        private set

    /** The state read before a send says this build is below the account's minimum. */
    fun markTooOld() {
        tooOld = true
    }

    override fun belowMinimum(accountId: String): Job? {
        if (accountId != this.accountId) return null
        // Set before the job is read: a job made after this read sees it before its first frame.
        tooOld = true
        return writing?.also { it.cancel() }
    }

    /** Published before the first frame, so a removal can cancel and join the writer. */
    @Volatile
    private var writing: Job? = null

    /** The job of the whole pairing, where it is watched whole ([watch]). */
    @Volatile
    private var pairing: Job? = null

    /** Set once the account went, where no pairing is watched whole: a [drain] ends at once, or does not start. */
    @Volatile
    private var drainCut = false

    /** Published before [drainCut] is read, so a removal can cancel and join the wait. */
    @Volatile
    private var draining: Job? = null

    /**
     * A removal of [device] or the optional [person] stops the writer. With a [pairing],
     * the job of the whole pairing, it ends that job too, and the removal waits for it.
     */
    fun watch(
        device: Id?,
        person: Id? = null,
        pairing: Job? = null,
    ) {
        this.device = device
        this.person = person
        if (pairing != null) this.pairing = pairing
    }

    override fun kept(
        accountId: String,
        kept: Set<Id>,
        active: Set<Id>,
    ): Job? = if (device != null && device !in active) accountRemoved(accountId) else null

    override fun keptWithPeople(
        accountId: String,
        kept: Set<Id>,
        active: Set<Id>,
        people: Set<Id>,
    ): Job? {
        val watched = person ?: return kept(accountId, kept, active)
        return if (watched !in people || device !in active) accountRemoved(accountId) else null
    }

    override fun accountRemoved(accountId: String): Job? {
        if (accountId != this.accountId) return null
        // A pairing that watches nothing yet has no writer to stop.
        val watched = device != null || person != null
        // Set before the job is read: a job made after this read sees it before its first frame.
        if (watched) removed = true
        // A pairing watched whole ends before anything else is published, and its writer and its
        // wait end with it: a wait cut alone, also one it registers meanwhile, would let it go on
        // and end as done. Its writer and its wait run inside it: it is over only once they are.
        val whole = pairing?.takeIf { watched }
        return whole?.also { it.cancel() } ?: cutAlone(watched)
    }

    /** Ends the wait, or the writer where [watched], of a pairing not watched whole; returns the job to wait for. */
    private fun cutAlone(watched: Boolean): Job? {
        // Set before the wait is read: a wait made after this read sees it before it starts.
        drainCut = true
        val drain = draining?.also { it.cancel() }
        val writer = writing?.takeIf { watched }?.also { it.cancel() }
        // The wait comes after the writer.
        return drain ?: writer
    }

    /**
     * Runs [pairing], the run of a pairing watched whole ([watch]), and returns what it returned,
     * or [stopped] where a removal began before it returned: the removal may cancel the job only
     * after its last wait. Where a removal cancelled it, it [show]s [stopped] first: the removal
     * waits for the job to show its outcome.
     */
    suspend fun <T> runWatched(
        stopped: () -> T,
        show: (T) -> Unit,
        pairing: suspend () -> T,
    ): T {
        val end = try {
            pairing()
        } catch (e: CancellationException) {
            if (removed) show(stopped())
            throw e
        }
        return if (removed) stopped() else end
    }

    /**
     * Waits for the pairing's connection to write what its room queued ([wait]). A removal of
     * the account ends the wait and joins it; one that came first skips it. What the pairing
     * returns stays the same.
     */
    suspend fun drain(wait: suspend () -> Unit) = coroutineScope {
        val job = launch(start = CoroutineStart.LAZY) { wait() }
        draining = job
        if (drainCut) job.cancel() else job.start()
        job.join()
    }

    /**
     * Invitations and recovery register the writer under the lock after checking the current
     * account. A later removal can cancel and join it. Every send also checks both flags before
     * each frame, including the first one, in case removal won the race with registration.
     */
    suspend fun send(
        wire: NativePairingWire,
        messages: List<MessageBytes>,
        registering: suspend (register: () -> Boolean) -> Boolean = { register -> register() },
    ): Boolean = coroutineScope {
        val job = async(start = CoroutineStart.LAZY) { wire.send(messages) { !removed && !tooOld } }
        val registered = registering {
            if (removed || tooOld) {
                false
            } else {
                writing = job
                true
            }
        }
        if (!registered) {
            job.cancel()
            return@coroutineScope false
        }
        job.start()
        job.join()
        if (job.isCancelled) false else job.await()
    }
}
