package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.editor.DraftCodec
import com.artemchep.keyguard.feature.editor.DraftEdits
import com.artemchep.keyguard.feature.editor.RowDescriptor
import com.artemchep.keyguard.presentation.editor.EditorChange
import kotlinx.serialization.json.Json

/** Typed codec at the boundary with the screen's heterogeneous persisted controls. */
internal class SectionCodec<T : Any>(
    private val codec: DraftCodec<T>,
    private val cast: (Any) -> T,
) {
    fun encode(value: Any?) = value?.let { codec.encode(cast(it)) }
    fun decode(text: String?) = text?.let(codec.decode)
}

internal inline fun <reified T : Any> DraftCodec<T>.sectionCodec() = SectionCodec(this) { it as T }

internal inline fun <reified T : Any> jsonControl() =
    DraftCodec<T>({ Json.encodeToString(it) }, { Json.decodeFromString(it) }).sectionCodec()

/** A control has the same stored type when comparing remote edits and recovering a draft. */
internal class RowMember<R, T : Any>(
    val name: String,
    val codec: SectionCodec<T>,
    val applies: (R) -> Boolean = { true },
    val read: (R) -> T?,
) {
    fun changed(
        before: R,
        after: R,
    ) = applies(before) && applies(after) && read(before) != read(after)
    fun matches(
        row: R,
        edits: DraftEdits,
        key: String,
    ) = applies(row) && edits.matches(key, read(row))
}

/** A section defaults to whole-value reconciliation. Only identified lists replay row edits. */
internal open class VaultSection<T>(
    val id: String,
    val read: (DSecret) -> T,
    private val controls: Map<String, SectionCodec<*>> = emptyMap(),
    val changeId: String = id,
) {
    open fun codec(key: String): SectionCodec<*>? = controls[key]

    open fun changes(
        before: DSecret,
        after: DSecret,
    ): List<EditorChange> = if (read(before) == read(after)) emptyList() else listOf(EditorChange(changeId))

    open fun reconcile(
        before: DSecret,
        after: DSecret,
        edits: DraftEdits,
        keys: Set<String>,
        useLatest: Boolean,
    ): Set<String>? = when {
        changes(before, after).isEmpty() -> keys
        useLatest -> emptySet()
        else -> null
    }
}

internal class VaultRowDefinition<R>(
    val id: String,
    val keyed: Boolean,
    val elementId: (R) -> String?,
)

internal class VaultListSection<R : Any>(
    id: String,
    read: (DSecret) -> List<R>,
    val elementId: ((R) -> String)? = null,
    val keyed: Boolean = false,
    val sameShape: (R, R) -> Boolean = { _, _ -> true },
    val members: List<RowMember<R, *>> = emptyList(),
    controls: Map<String, SectionCodec<*>> = emptyMap(),
    private val recoverNewRows: Boolean = true,
) : VaultSection<List<R>>(id, read) {
    val rows = VaultRowDefinition(id, keyed, elementId ?: { _: R -> null })

    private val codecs = controls + members.associate { it.name to it.codec }
    private val descriptors = DraftCodec<List<RowDescriptor>>(
        { Json.encodeToString(it) },
        { text ->
            Json.decodeFromString<List<RowDescriptor>>(text).filter {
                recoverNewRows || !isAdded(it.key)
            }
        },
    ).sectionCodec()

    init {
        require(!keyed || elementId != null)
    }

    fun ids(item: DSecret) = read(item).map(requireNotNull(elementId))

    fun isAdded(key: String) = key.startsWith("$id.items.")

    override fun codec(key: String): SectionCodec<*>? = when {
        key == "$id.keys" -> descriptors
        !recoverNewRows && isAdded(key) -> null
        else -> codecs[key.substringAfterLast('.')]
    }

    override fun changes(
        before: DSecret,
        after: DSecret,
    ) = elementId?.let {
        storedRows(id, read(before), read(after), it, members)
    } ?: super.changes(before, after)

    override fun reconcile(
        before: DSecret,
        after: DSecret,
        edits: DraftEdits,
        keys: Set<String>,
        useLatest: Boolean,
    ): Set<String>? {
        if (changes(before, after).isEmpty()) return keys
        val revision = if (keyed) revision(before, after) else null
        return when {
            revision != null -> revision.rebase(edits, keys, useLatest)
            useLatest -> emptySet()
            else -> null
        }
    }
}
