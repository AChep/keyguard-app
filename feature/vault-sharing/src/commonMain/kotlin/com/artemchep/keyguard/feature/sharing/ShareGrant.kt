package com.artemchep.keyguard.feature.sharing

/** Stays on the owner. A later revision is a different item for consent purposes. */
data class SharedItem(
    val account: String,
    val id: String,
    val revision: String,
)

/**
 * One verified channel, serialized by its owner. Times are elapsed milliseconds.
 * The first approval fixes the entire set. Empty selection means a single use.
 */
class ShareGrant(setupMs: Long) {
    private var deadline = setupMs.also { require(it in 1..ShareInvite.SETUP_MS) }
    private var promptDeadline: Long? = null
    private var sequence = 0
    private var nextRequest = 0L
    private var selection = emptySet<SharedItem>()

    val ended: Boolean get() = deadline == 0L
    val account: String? get() = selection.firstOrNull()?.account

    fun remaining(now: Long): Long = (minOf(deadline, promptDeadline ?: deadline) - now).coerceAtLeast(0)

    fun begin(
        id: Int,
        now: Long,
    ) {
        check(remaining(now) > 0 && now >= nextRequest && promptDeadline == null && id == sequence + 1)
        sequence = id
        promptDeadline = now + REVIEW_MS
        nextRequest = now + INTERVAL_MS
    }

    fun permits(item: SharedItem): Boolean = !ended && (selection.isEmpty() || item in selection)

    /** Consume before writing. A failed write must never be retried. */
    fun approve(
        id: Int,
        item: SharedItem,
        scope: Set<SharedItem>,
        now: Long,
    ): Long {
        check(permits(item))
        if (scope.isNotEmpty()) {
            check(selection.isEmpty() && item in scope && scope.all { it.account == item.account })
        }
        finish(id, now)
        if (scope.isNotEmpty()) {
            selection = scope.toSet()
            deadline = now + GRANT_MS
        }
        if (selection.isEmpty()) end()
        return remaining(now)
    }

    fun decline(
        id: Int,
        now: Long,
    ): Long {
        finish(id, now)
        if (selection.isEmpty()) end()
        return remaining(now)
    }

    private fun finish(
        id: Int,
        now: Long,
    ) {
        check(id == sequence && promptDeadline != null && remaining(now) > 0)
        promptDeadline = null
    }

    fun end() {
        deadline = 0
        selection = emptySet()
    }

    companion object {
        const val GRANT_MS = 300_000L
        const val REVIEW_MS = 60_000L
        private const val INTERVAL_MS = 2_000L
    }
}
