package com.artemchep.keyguard.android.autofillkeyboard

import android.os.SystemClock
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.di.resolve
import com.artemchep.keyguard.feature.autofillkeyboard.ContextKey
import com.artemchep.keyguard.feature.autofillkeyboard.ItemRef
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update

/** The picks and grants of the vault [MasterSession.Key.session], or null once it is retired. */
internal fun MasterSession.Key.autofillKeyboardSelectionStore(): AutofillKeyboardSelectionStore? =
    session.resolve { get<AutofillKeyboardSelectionStore>() }

/** The picks and grants of the open vault, or null while it is locked. */
internal fun GetVaultSession.autofillKeyboardSelectionStores(): Flow<AutofillKeyboardSelectionStore?> =
    invoke()
        .map { session -> (session as? MasterSession.Key)?.autofillKeyboardSelectionStore() }
        .distinctUntilChanged()

/**
 * What the user chose for the keyboard in each context: the item, the
 * re-prompt items they verified, and the items already filled. Lives in
 * the vault session, outside the keyboard service, so a pick made in
 * Keyguard's activity reaches the keyboard and survives the service being
 * destroyed, and ends when the vault locks.
 *
 * Every entry expires [TTL] after it was last set. Holds no values.
 */
class AutofillKeyboardSelectionStore(
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    companion object {
        val TTL = 2.minutes
    }

    /** The item the user chose in a context. */
    data class Selection(
        val ref: ItemRef,
        /**
         * Add the context's app or website to the item after its first
         * fill, even if saving URIs is off: the user picked "Autofill and
         * save URI".
         */
        val forceAddUri: Boolean,
        /** When it was set, on the clock of the store. */
        val atMs: Long,
    )

    /** An item in a context. */
    data class ContextItem(
        val key: ContextKey,
        val ref: ItemRef,
    )

    data class Entries(
        val selections: Map<ContextKey, Selection> = emptyMap(),
        /** When the user verified each re-prompt item in each context. */
        val grants: Map<ContextItem, Long> = emptyMap(),
        /** When each item was first filled in each context. */
        val filled: Map<ContextItem, Long> = emptyMap(),
    ) {
        fun selection(key: ContextKey): Selection? = selections[key]

        /**
         * Whether the user chose the item [ref] in the context of the [key]
         * with "Autofill and save URI", see [Selection.forceAddUri].
         */
        fun forceAddUri(
            key: ContextKey,
            ref: ItemRef,
        ): Boolean = selections[key]
            ?.takeIf { it.ref == ref }
            ?.forceAddUri == true

        /** The re-prompt items the user verified in the context of the [key]. */
        fun grants(key: ContextKey): Set<ItemRef> = grants.keys
            .filter { it.key == key }
            .mapTo(mutableSetOf()) { it.ref }

        internal fun liveAt(nowMs: Long): Entries {
            val minAtMs = nowMs - TTL.inWholeMilliseconds
            return Entries(
                selections = selections.filterValues { it.atMs > minAtMs },
                grants = grants.filterValues { it > minAtMs },
                filled = filled.filterValues { it > minAtMs },
            )
        }

        /** When the next entry expires, or null if there is none. */
        internal fun nextExpiryAtMs(): Long? {
            val oldestAtMs = sequenceOf(
                selections.values.asSequence().map { it.atMs },
                grants.values.asSequence(),
                filled.values.asSequence(),
            ).flatten().minOrNull()
            return oldestAtMs?.plus(TTL.inWholeMilliseconds)
        }
    }

    private val sink = MutableStateFlow(Entries())

    /** The live entries. Emits again on every change and when an entry expires. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val entries: Flow<Entries> = sink
        .transformLatest { all ->
            while (true) {
                val nowMs = now()
                val live = all.liveAt(nowMs)
                emit(live)
                val expiresAtMs = live.nextExpiryAtMs()
                    ?: break
                delay((expiresAtMs - nowMs).coerceAtLeast(1L))
            }
        }
        .distinctUntilChanged()

    /** The live entries now. */
    fun snapshot(): Entries = sink.value.liveAt(now())

    /** See [Entries.forceAddUri]. */
    fun forceAddUri(
        key: ContextKey,
        ref: ItemRef,
    ): Boolean = snapshot().forceAddUri(key, ref)

    /**
     * The user chose the item [ref] in the context of the [key]. Without a
     * [forceAddUri], keeps that of the choice if it is the same item: the
     * user stays on the item they picked in Keyguard.
     */
    fun select(
        key: ContextKey,
        ref: ItemRef,
        forceAddUri: Boolean? = null,
    ) {
        val nowMs = now()
        sink.update { entries ->
            val live = entries.liveAt(nowMs)
            val selection = Selection(
                ref = ref,
                forceAddUri = forceAddUri ?: live.forceAddUri(key, ref),
                atMs = nowMs,
            )
            live.copy(selections = live.selections + (key to selection))
        }
    }

    /** The user verified the re-prompt item [ref] for the context of the [key]. */
    fun grant(
        key: ContextKey,
        ref: ItemRef,
    ) {
        val nowMs = now()
        sink.update { entries ->
            entries.liveAt(nowMs).run {
                copy(grants = grants + (ContextItem(key, ref) to nowMs))
            }
        }
    }

    /**
     * Notes that the item [ref] was filled in the context of the [key].
     * Returns true if that is its first fill there since the last one
     * expired.
     */
    fun markFilled(
        key: ContextKey,
        ref: ItemRef,
    ): Boolean {
        val nowMs = now()
        val item = ContextItem(key, ref)
        var first = false
        sink.update { entries ->
            val live = entries.liveAt(nowMs)
            first = item !in live.filled
            if (first) {
                live.copy(filled = live.filled + (item to nowMs))
            } else {
                live
            }
        }
        return first
    }
}
