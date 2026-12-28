package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.usecase.ChangeCipherTagsById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.tags
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherPart
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherParts
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyCipherById

class ChangeCipherTagsByIdImpl(
    private val modifyCipherById: ModifyCipherById,
) : ChangeCipherTagsById {
    override fun invoke(
        cipherIdsToTags: Map<String, List<String>>,
    ): IO<Unit> = withReads(cipherIdsToTags, reads = emptyMap())

    // The dialog was opened on the items: it gives the revisions it read.
    override fun withReads(
        cipherIdsToTags: Map<String, List<String>>,
        reads: Map<String, Long>,
    ): IO<Unit> = change(cipherIdsToTags, reads, opened = null)

    override fun fromDialog(
        cipherIdsToTags: Map<String, List<String>>,
        opened: List<String>,
        reads: Map<String, Long>,
    ): IO<Unit> = change(cipherIdsToTags, reads, opened = opened)

    private fun change(
        cipherIdsToTags: Map<String, List<String>>,
        reads: Map<String, Long>,
        opened: List<String>?,
    ): IO<Unit> = modifyCipherById(
        cipherIdsToTags.keys,
        parts = CipherParts.Of(CipherPart.Tags),
        reads = reads,
    ) { model ->
        val wanted = normalizeCipherTags(cipherIdsToTags.getValue(model.cipherId))
        val tags = when {
            // A dialog opened on several items changes, in a native row, only
            // what its user changed: the tags added and taken out.
            isNative && opened != null -> changedTags(model.data_.tags, opened, wanted)
            // A tag of a native account is named by the name the row holds, not
            // by the dialog's spelling of it: a tag that stays is not signed.
            isNative -> {
                val held = model.data_.tags.associateBy { it.name.trim() }
                wanted.map { tag -> held[tag] ?: BitwardenCipher.Tag(name = tag) }
            }

            else -> wanted.map { tag -> BitwardenCipher.Tag(name = tag) }
        }
        model.copy(
            data_ = BitwardenCipher.tags.set(model.data_, tags),
        )
    }.map { Unit }
}

/**
 * The tags [held] of a row with the difference between [opened], what a dialog showed, and
 * [wanted], what it ended with: a tag taken out goes, named as the row spells it; a tag added
 * comes last, unless the row has it already.
 */
private fun changedTags(
    held: List<BitwardenCipher.Tag>,
    opened: List<String>,
    wanted: List<String>,
): List<BitwardenCipher.Tag> {
    val shown = normalizeCipherTags(opened).toSet()
    val removed = shown - wanted.toSet()
    val kept = held.filter { it.name.trim() !in removed }
    val have = kept.mapTo(mutableSetOf()) { it.name.trim() }
    val added = wanted.filter { it !in shown && it !in have }
    return kept + added.map { BitwardenCipher.Tag(name = it) }
}

internal fun normalizeCipherTags(
    tags: List<String>,
): List<String> {
    val seen = linkedSetOf<String>()
    return buildList {
        tags.forEach { tag ->
            val value = tag.trim()
            if (value.isBlank()) {
                return@forEach
            }
            if (seen.add(value)) {
                add(value)
            }
        }
    }
}
