package com.artemchep.keyguard.provider.bitwarden.usecase.util

/**
 * A part of an item that a command changes, by its pointer into the stored form. A list is
 * named by its own pointer: its elements are matched by their `elementId`, and an element
 * with none is new.
 */
enum class CipherPart(val pointer: String) {
    Name("/name"),
    Reprompt("/reprompt"),
    DeletedDate("/deletedDate"),
    ArchivedDate("/archivedDate"),
    LoginUsername("/login/username"),
    LoginPassword("/login/password"),
    LoginPasswordRevisionDate("/login/passwordRevisionDate"),
    LoginTotp("/login/totp"),
    GpgKey("/gpgKey"),

    // Lists.
    Tags("/tags"),
    Fields("/fields"),
    LoginUris("/login/uris"),
    LoginFido2Credentials("/login/fido2Credentials"),
    PasswordHistory("/passwordHistory"),

    // The person's own, written to their view of the item.
    Favorite("/favorite"),
    FolderId("/folderId"),
    IgnoredAlerts("/ignoredAlerts"),
}

/**
 * What a command means of a row of a native account. Every
 * caller of [ModifyCipherById] says it, so that a native row is signed with exactly the parts
 * the command changes. It means nothing for a row of another account.
 */
sealed interface CipherParts {
    /**
     * The command changes [parts]: the save reads the change off the row before and after.
     * Each list of [emptied] is emptied whole, also of the elements the row does not show.
     */
    class Of(
        val parts: Set<CipherPart>,
        val emptied: Set<CipherPart> = emptySet(),
    ) : CipherParts {
        constructor(vararg parts: CipherPart) : this(parts.toSet())

        override fun toString(): String = "CipherParts.Of($parts, emptied=$emptied)"
    }

    /** The command means nothing of a native row: such a row is left as it is. */
    data object None : CipherParts
}

/** A part of a folder that a command changes. */
enum class FolderPart(val pointer: String) {
    Name("/name"),
    ParentId("/parentId"),
    HierarchyMode("/hierarchyMode"),
}

/** What a command means of a folder of a native account. */
sealed interface FolderParts {
    /** The command changes [parts]. */
    class Of(val parts: Set<FolderPart>) : FolderParts {
        override fun toString(): String = "FolderParts.Of($parts)"
    }

    /**
     * The command deletes the folder: its `/name`, so its row goes. [withItems] puts the
     * items filed in it in the trash, in the same save.
     */
    data class Delete(val withItems: Boolean) : FolderParts
}
