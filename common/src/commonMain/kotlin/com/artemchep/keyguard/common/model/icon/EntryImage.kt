package com.artemchep.keyguard.common.model.icon

import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable

/**
 * A missing value on a stored cipher predates image sync. [None] is an explicit
 * absence. A KeePass reference is local to its account and may be unresolved.
 * Only the domain projection attaches the catalog preview to a reference.
 */
@Serializable
data class EntryImage(
    val png: String? = null,
    val reference: Reference? = null,
) {
    @Serializable
    data class Reference(val accountId: String, val uuid: Uuid)

    /** Pixels carried by the item itself rather than by a KeePass catalog entry. */
    val isInline: Boolean get() = png != null && reference == null

    fun localReference(accountId: String): Reference? = reference?.takeIf { it.accountId == accountId }

    fun forAccount(accountId: String): EntryImage = when {
        reference == null -> this
        reference.accountId == accountId -> copy(png = null)
        else -> copy(reference = null)
    }

    override fun toString(): String = "EntryImage(redacted)"

    companion object {
        val None = EntryImage()

        /** Maps a row of the `entryIcon.previews` query. */
        fun preview(accountId: String, uuid: String, png: String?): EntryImage =
            EntryImage(png, Reference(accountId, Uuid.parse(uuid)))

        fun fromKeePass(accountId: String, uuid: Uuid?): EntryImage =
            if (uuid == null) None else EntryImage(reference = Reference(accountId, uuid))
    }
}
