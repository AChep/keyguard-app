package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.editor.DraftLease
import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.presentation.editor.EditorSessionStatus
import com.artemchep.keyguard.presentation.editor.RestoredEdits
import com.artemchep.keyguard.res.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import kotlin.time.Instant

/** Existing edits store a patch. New items have no baseline and include their destination. */
@Serializable
internal data class DraftPayload(
    val revision: Long?,
    val groups: Set<String>,
    val pending: Set<String>,
    val values: Map<String, String?>,
    // Routes the write. The form already stores its ownership.
    @Transient
    val newAccountId: String? = null,
) {
    override fun toString() = "DraftPayload([redacted])"

    fun verify(current: Long?) = RestoredEdits(
        groups = groups,
        unverified = if (revision != null && revision == current) pending else groups,
    )
}

internal suspend fun RememberStateFlowScope.openEditorDraft(
    store: EditorDraftStore,
    target: DraftTarget,
    reselectFiles: (DraftPayload) -> Boolean = { false },
): EditorDraft? {
    val id = mutablePersistedFlow<String?>("editor.draft.id") { null }
    val lease = runCatchingUnlessCancelled { store.open(target, id.value) }
        .onFailure { draftError() }.getOrNull() ?: return null
    val data = lease.restored?.let {
        runCatchingUnlessCancelled { Json.decodeFromString<DraftPayload>(it) }
            .onFailure { draftError() }.getOrNull()
    }
    val warm = id.value == lease.id
    id.value = lease.id
    // Live screen fields survive a lock and may be newer than the last database write.
    return EditorDraft(this, lease, data, warm, reselectFiles)
}

private suspend fun RememberStateFlowScope.draftError() {
    message(ToastMessage(type = ToastMessage.Type.ERROR, title = translate(Res.string.editor_draft_error)))
}

internal class EditorDraft(
    private val scope: RememberStateFlowScope,
    val lease: DraftLease,
    val restored: DraftPayload?,
    val warm: Boolean,
    reselectFiles: (DraftPayload) -> Boolean,
) {
    // A lock reuses the live editor. Retain its original notice and timestamp even
    // though subsequent checkpoints have updated the database row.
    private val restoredAt = scope.mutablePersistedFlow<Long?>("editor.draft.restoredAt") { null }
    private val files = scope.mutablePersistedFlow("editor.draft.reselectFiles") { false }
    val timestamp get() = restoredAt.value?.let(Instant::fromEpochMilliseconds)
    val needsFiles get() = files.value

    fun notice(discard: (() -> Unit)?) = timestamp?.let {
        EditorState.RestoredDraft(it, needsFiles, discard)
    }

    private data class Write(
        val generation: Long,
        val data: DraftPayload?,
    )

    private val writes = MutableStateFlow(Write(0, null))
    private val writer = Mutex()
    private var blocked = false

    init {
        if (!warm) {
            restoredAt.value = lease.updatedAt.takeIf { restored != null }
            files.value = restored?.let(reselectFiles) == true
        }
        scope.screenScope.launch {
            var written: Write? = null
            try {
                // Conflate typing while a write is in flight. Always persist the first edit.
                writes.collect { write ->
                    val data = write.data ?: return@collect
                    writer.withLock {
                        if (write.generation != writes.value.generation) return@withLock
                        runCatchingUnlessCancelled { persist(data) }
                            .onSuccess { written = write }
                            .onFailure { scope.draftError() }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    writer.withLock {
                        runCatchingUnlessCancelled {
                            writes.value.takeUnless { it == written }?.data?.let { persist(it) }
                        }
                        runCatchingUnlessCancelled { lease.release() }
                    }
                }
            }
        }
    }

    private suspend fun persist(data: DraftPayload) {
        val payload = data.takeIf { it.groups.isNotEmpty() }?.let { Json.encodeToString(it) }
        val saved = lease.checkpoint(payload, data.newAccountId)
        if (!saved && !blocked) {
            scope.message(ToastMessage(title = scope.translate(Res.string.editor_draft_occupied)))
        }
        blocked = !saved
    }

    fun checkpoint(data: DraftPayload) {
        writes.value = writes.value.copy(data = data)
    }

    fun dismissNotice() {
        restoredAt.value = null
        files.value = false
    }

    /** Wait for an in-flight write and invalidate queued writes, including the shutdown flush. */
    suspend fun clear(): Boolean = runCatchingUnlessCancelled {
        writer.withLock {
            lease.clear()
            writes.value = Write(writes.value.generation + 1, null)
        }
    }.onFailure {
        val title = scope.translate(Res.string.editor_draft_discard_error)
        scope.message(ToastMessage(type = ToastMessage.Type.ERROR, title = title))
    }.isSuccess

    /** Called only after every guard approved and the router revalidated the removal. */
    fun retire(done: () -> Unit) {
        scope.appScope.launch(Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) { discard() }
            } finally {
                done()
            }
        }
    }

    suspend fun discard(): Boolean = runCatchingUnlessCancelled { lease.discard() }
        .onFailure { scope.draftError() }.isSuccess
}

/** Adapters supply the revision and the controls owned by the changed groups. */
internal class EditorRecovery<D : Any, V : Any>(
    val draft: EditorDraft,
    private val revision: (V) -> Long?,
    private val prepare: (DraftPayload) -> DraftPayload = { it },
    private val create: ((D, Set<String>) -> DraftPayload?)? = null,
    private val capture: (D, Set<String>) -> Map<String, String?>?,
) {
    private var restored = draft.restored
    private var hadEdits = false

    fun verify(version: V) = restored?.let(prepare)?.verify(revision(version)).also { restored = null }

    fun update(
        input: D,
        version: V?,
        status: EditorSessionStatus,
    ) {
        val groups = status.editedGroups
        val payload = if (version == null) {
            create?.invoke(input, groups) ?: return
        } else {
            val values = capture(input, groups) ?: return // A section is still being rebuilt.
            DraftPayload(revision(version), groups, status.incoming.keys.intersect(groups), values)
        }
        // An attachment-only recovery still needs its warning even if there are
        // no file grants to restore. A subsequent full revert ends the notice.
        if (status.dirty) hadEdits = true
        if (!status.dirty && (hadEdits || !draft.needsFiles)) draft.dismissNotice()
        draft.checkpoint(payload)
    }
}
