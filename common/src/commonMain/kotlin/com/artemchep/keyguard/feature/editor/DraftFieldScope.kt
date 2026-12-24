package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.navigation.state.PersistedStorage
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.EditorChange
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** Tracks persisted inputs for the active page, including invalid text and nested list fields. */
internal class DraftFieldScope(
    private val parent: RememberStateFlowScope,
    override val screenScope: CoroutineScope,
    private val shared: Set<String>,
    private val prefix: String,
    private val restored: Map<String, Any?> = emptyMap(),
    private val textRevision: Int = 0,
    val newItem: Boolean = false,
) : RememberStateFlowScope by parent {
    override val coroutineContext get() = screenScope.coroutineContext
    private class Field(
        private val baseline: Any?,
        private val rows: DraftRows?,
        val sink: StateFlow<*>,
        val observer: Job,
        val serialized: () -> Any?,
        val retain: (String) -> Unit,
    ) {
        val initial get() = rows?.initial ?: baseline
    }
    private val lock = SynchronizedObject()
    private var fields = mutableMapOf<String, Field>()
    private val lists = MutableStateFlow<Map<String, DraftRows>>(emptyMap())

    fun registerRows(rows: DraftRows) {
        lists.update { it + (rows.listKey to rows) }
    }

    fun reorder(orders: Map<String, List<String>>): Boolean {
        val registered = lists.value
        val apply = orders.map { (id, ids) ->
            registered["$id.keys"]?.prepareReorder(ids) ?: return false
        }
        apply.forEach { it() }
        return true
    }

    fun describe(edits: DraftEdits): List<EditorChange> = buildList {
        val remaining = edits.keys.toMutableSet()
        for (rows in lists.value.values) addAll(rows.changes(edits, remaining))
        remaining.forEach { add(EditorChange(it)) }
    }

    // A row factory can suspend between registrations. Rebuilding a combine of all sinks
    // at each step repeatedly cancels and restarts every earlier field's collector.
    private val revision = MutableStateFlow(0L)
    val changes = revision.map { Unit }

    private fun changed() = revision.update { it + 1 }

    fun edits() = DraftEdits(
        buildMap {
            synchronized(lock) {
                fields.forEach { (key, field) ->
                    val current = draftValue(field.sink.value)
                    if (current != field.initial) put(key, current)
                }
            }
        },
    )

    /** New items and added rows must include their prefilled controls as well as edits. */
    fun checkpoint(edits: DraftEdits): Map<String, Any?> {
        val added = edits.addedKeys(lists.value.keys)
        val selected = synchronized(lock) {
            when {
                newItem -> fields.toMap()

                added.isEmpty() -> buildMap {
                    for (key in edits.keys) fields[key]?.let { put(key, it) }
                }

                else -> fields.filterKeys { it in edits || it.substringBeforeLast('.') in added }
            }
        }
        return selected.mapValues { it.value.serialized() }
    }

    private fun restoredValue(key: String): Any? {
        val value = restored.getValue(key)
        val rows = lists.value[key] ?: return value
        // An original can disappear while the editor is closed. Never ask its factory
        // to recreate a missing attachment or bind a different type of control.
        val original = rows.initial.toSet()
        return (value as List<*>).filterIsInstance<RowDescriptor>().filter {
            it.key.contains(".items.") || it in original
        }
    }

    // Same forwarding boundary as RememberStateFlowScopeImpl. Call sites supply the concrete
    // type and storage; the registry only observes values and never persists its own objects.
    @Suppress("MutablePersistedFlowTypeSafety")
    override fun <T> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        initialValue: () -> T,
    ) = mutablePersistedFlow(key, storage, { _, v -> v }, { _, v -> v }, initialValue)

    // Preserve the caller's serializer and storage unchanged when applying the page prefix.
    @Suppress("MutablePersistedFlowTypeSafety")
    override fun <T, S> mutablePersistedFlow(
        key: String,
        storage: PersistedStorage,
        serialize: (Json, T) -> S,
        deserialize: (Json, S) -> T,
        initialValue: () -> T,
    ): MutableStateFlow<T> {
        if (key in shared || storage is PersistedStorage.InDisk) {
            return parent.mutablePersistedFlow(key, storage, serialize, deserialize, initialValue)
        }
        val initial by lazy(initialValue)
        val sink = parent.mutablePersistedFlow(prefix + key, storage, serialize, deserialize) {
            if (key in restored) {
                // The feature adapter supplies the same serialized type as the bundle.
                @Suppress("UNCHECKED_CAST")
                deserialize(Json, restoredValue(key) as S)
            } else {
                seedText(initial, textRevision)
            }
        }
        if (synchronized(lock) { key !in fields }) {
            // Added rows have no initial argument on restore. Their presence is already a change
            // in the parent list. Never re-run an attachment initializer with a missing file.
            val restoredIdentity = key.endsWith(".identity") && ".initial." !in key
            val baseline = when {
                ".items." in key || restoredIdentity -> sink.value
                else -> initial
            }
            // Publish the field before collecting its initial value, even on Main.immediate.
            val observer = screenScope.launch(start = CoroutineStart.LAZY) {
                sink.collect { changed() }
            }
            val field = Field(
                draftValue(baseline),
                lists.value[key],
                sink,
                observer,
                { serialize(Json, sink.value) },
            ) { nextPrefix ->
                // Rebind through the original typed storage adapter. Delayed callbacks
                // from the previous page can only change its retired sink.
                parent.mutablePersistedFlow(nextPrefix + key, storage, serialize, deserialize) { sink.value }
            }
            val registered = synchronized(lock) { fields.getOrPut(key) { field } }
            if (registered === field) observer.start() else observer.cancel()
        }
        return sink
    }

    override fun clearPersistedFlow(key: String) {
        val removed = synchronized(lock) { fields.remove(key) }
        removed?.observer?.cancel()
        parent.clearPersistedFlow(prefix + key)
        if (removed != null) changed()
    }

    fun replacePage(
        nextPrefix: String,
        retain: DraftEdits,
    ): Int {
        // New rows can have an initial value without an edited member. Copy only
        // those that survive, even if a removed row has yet to release its fields.
        val added = retain.addedKeys(lists.value.keys)
        val retired = synchronized(lock) { fields.also { fields = mutableMapOf() } }
        var lastRevision = textRevision
        retired.forEach { (key, field) ->
            val cell = field.sink.value as? TextCell
            if (cell != null) lastRevision = maxOf(lastRevision, cell.revision)
            field.observer.cancel()
            if (key in retain || (added.isNotEmpty() && key.substringBeforeLast('.') in added)) field.retain(nextPrefix)
            parent.clearPersistedFlow(prefix + key)
        }
        changed()
        return lastRevision + 1
    }
}

// The same row can remain mounted in Compose and SwiftUI across a page replacement.
// Its new value must be distinguishable from an echo of the user's last keystroke.
private fun <T> seedText(
    value: T,
    textRevision: Int,
): T {
    if (value !is TextCell || textRevision == 0) return value
    // TextCell is final, so its copy has the same type as the supplied value.
    @Suppress("UNCHECKED_CAST")
    return value.copy(revision = textRevision) as T
}

// A programmatic revision alone does not change the draft.
private fun draftValue(value: Any?) = if (value is TextCell) value.text else value
