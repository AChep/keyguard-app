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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.StringResource

/** Only changed controls go into the encrypted vault. No baseline values or UI callbacks. */
@Serializable
internal data class DraftPayload(
    val revision: Long?,
    val groups: Set<String>,
    val pending: Set<String>,
    val values: Map<String, String?>,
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
    notice: (DraftPayload) -> StringResource = { Res.string.editor_draft_restored },
): EditorDraft? {
    val id = mutablePersistedFlow<String?>("editor.draft.id") { null }
    val lease = runCatchingUnlessCancelled { store.open(target, id.value) }
        .onFailure { draftError() }.getOrNull() ?: return null
    val data = lease.restored?.let {
        runCatchingUnlessCancelled { Json.decodeFromString<DraftPayload>(it) }
            .onFailure { draftError() }.getOrNull()
    }
    val warm = id.value == lease.id
    if (data != null && !warm) {
        message(ToastMessage(title = translate(notice(data))))
    }
    id.value = lease.id
    // Live screen fields survive a lock and may be newer than the last database write.
    return EditorDraft(this, lease, data, warm)
}

private suspend fun RememberStateFlowScope.draftError() {
    message(ToastMessage(type = ToastMessage.Type.ERROR, title = translate(Res.string.editor_draft_error)))
}

internal class EditorDraft(
    private val scope: RememberStateFlowScope,
    val lease: DraftLease,
    val restored: DraftPayload?,
    val warm: Boolean,
) {
    private val writes = MutableStateFlow<DraftPayload?>(null)

    init {
        scope.screenScope.launch {
            var written: DraftPayload? = null
            try {
                // Conflate typing while a write is in flight. Always persist the first edit.
                writes.filterNotNull().collect { data ->
                    runCatchingUnlessCancelled { persist(data) }
                        .onSuccess { written = data }
                        .onFailure { scope.draftError() }
                }
            } finally {
                withContext(NonCancellable) {
                    runCatchingUnlessCancelled {
                        writes.value?.takeUnless { it == written }?.let { persist(it) }
                    }
                    runCatchingUnlessCancelled { lease.release() }
                }
            }
        }
    }

    private suspend fun persist(data: DraftPayload) {
        val payload = data.takeIf { it.groups.isNotEmpty() }?.let { Json.encodeToString(it) }
        lease.checkpoint(payload)
    }

    fun checkpoint(data: DraftPayload) {
        writes.value = data
    }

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
    private val capture: (D, Set<String>) -> Map<String, String?>?,
) {
    private var restored = draft.restored

    fun verify(version: V) = restored?.let(prepare)?.verify(revision(version)).also { restored = null }

    fun update(
        input: D,
        version: V,
        status: EditorSessionStatus,
    ) {
        val groups = status.editedGroups
        val values = capture(input, groups) ?: return // A section is still being rebuilt.
        draft.checkpoint(DraftPayload(revision(version), groups, status.incoming.keys.intersect(groups), values))
    }
}
