package com.artemchep.keyguard.provider.nativeaccount.save

import com.artemchep.keyguard.common.model.icon.IconPng
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentKeyMetadata
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeSealedBlob
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeRowsWritten

// What a save is given and what it answers. A value may be a secret:
// nothing here prints one.

/** The kinds of row a native account writes. Account metadata compares the edited value directly. */
enum class NativeRowKind {
    Cipher,
    Folder,
    Collection,
    Account,
}

/**
 * A row the writer read to decide on its changes, by its kind and its id, and the revision it
 * had then. Code that reads a row under the lock
 * and decides there has nothing to give.
 */
data class NativeRead(
    val kind: NativeRowKind,
    val id: String,
    val revision: Long,
)

/**
 * One change to a part. A path is a JSON pointer into the stored
 * form: `/login/password` of an item, `/favorite` of the person's view of it, `/name` of a
 * folder. A list is named by its own pointer, `/login/uris`, and its element by its id.
 */
sealed interface NativePartChange {
    /**
     * Sets the part [path] to [json], the JSON the stored form's serializer writes there.
     * Unless [whole], it is written over the value the account holds: the members the build's
     * model has there are [json]'s, and every other member stays. Where the account does not
     * hold that value, or cannot read it, such a change is refused; a [whole] value is written
     * as it stands.
     */
    class Set(
        val path: String,
        val json: String,
        val whole: Boolean = false,
    ) : NativePartChange {
        override fun toString(): String = "Set($path)"
    }

    /** Deletes the part [path], also where it shows nothing because its value is not received. */
    class Delete(val path: String) : NativePartChange {
        override fun toString(): String = "Delete($path)"
    }

    /** Takes out every element of the list [list] that is there, also one the row does not show. */
    class EmptyList(val list: String) : NativePartChange {
        override fun toString(): String = "EmptyList($list)"
    }
}

/** One change of a save. */
sealed interface NativeChange {
    /** Only this person's devices exchange this item. [previous] is the image the editor showed. */
    class PersonalIcon(
        val png: String?,
        val previous: String?,
    ) : NativeChange {
        init {
            require(png == null || IconPng.isValid(png))
        }

        override fun toString(): String = "PersonalIcon(redacted)"
    }

    /**
     * A new item, the one change that is given a row: its id is the row's `cipherId`, a
     * UUID no row has. Every part of its body is set, and a list of two or more elements gets
     * its order. The person's own members of the row, `favorite`, `folderId` and
     * `ignoredAlerts`, go to their view of it. A file in it must be sealed already: an
     * attachment names a blob this device sealed.
     *
     * @property collection the id of its collection's row; null for the one collection of the
     * account the device may write to.
     * @property carried values by path that a copy carries from an item of another account
     * as they are: paths this build does not know that a later build of format 1 could have
     * added as parts. A path this build knows is refused.
     */
    class NewItem(
        val row: BitwardenCipher,
        val collection: String? = null,
        val carried: Map<String, String> = emptyMap(),
    ) : NativeChange {
        override fun toString(): String = "NewItem(${row.cipherId})"
    }

    /**
     * Parts of the item [cipherId].
     *
     * @property shown its writer showed the values that are also there at these parts.
     */
    class Parts(
        val cipherId: String,
        val parts: List<NativePartChange>,
        val shown: Boolean = false,
    ) : NativeChange {
        override fun toString(): String = "Parts($cipherId, $parts)"
    }

    /**
     * An item [before] and [after], two rows of one item,
     * and the [parts] its writer means: parts and lists of the item by their pointers, and
     * `/favorite`, `/folderId`, `/ignoredAlerts` of the person's view. The change is read off
     * the two, a list's elements matched by id; an element with no id is new. The order of a
     * list in [ordered] is written as the user put it.
     */
    class Rows(
        val before: BitwardenCipher,
        val after: BitwardenCipher,
        val parts: kotlin.collections.Set<String>,
        val ordered: kotlin.collections.Set<String> = emptySet(),
        val shown: Boolean = false,
    ) : NativeChange {
        override fun toString(): String = "Rows(${after.cipherId}, $parts)"
    }

    /**
     * A copy of the item [cipherId] as a new item [newCipherId] of the same account, made from
     * the values as the account holds them: a member
     * this build does not know goes along, its elements get ids of the new item and an order
     * goes along in them, `/copies` and `/movedFrom` never do. [parts] are set on the copy,
     * such as its name.
     *
     * @property collection the id of the copy's collection's row; null for the item's own.
     * @property view the person's own of the copy, `favorite`, `folderId` and
     * `ignoredAlerts` of this row, written to their view of it in the same save as a new
     * item's are; null for none.
     * @property attachments the file of each attachment of the item sealed again into a new
     * blob under a new key, by the id of its element in the item: the
     * copy's element names it, and holds the rest as the account holds it. An attachment it
     * does not give names the item's own blob, and the save refuses it.
     */
    class Copy(
        val cipherId: String,
        val newCipherId: String,
        val parts: List<NativePartChange> = emptyList(),
        val collection: String? = null,
        val view: BitwardenCipher? = null,
        val attachments: Map<String, NativeSealedBlob> = emptyMap(),
    ) : NativeChange {
        override fun toString(): String = "Copy($cipherId -> $newCipherId)"
    }

    /**
     * The person's own of the item [cipherId], at `/favorite`, `/folderId` and
     * `/ignoredAlerts/‹type›` of their view of it: written to their
     * private part, whatever the item's collection allows.
     */
    class View(
        val cipherId: String,
        val parts: List<NativePartChange>,
        val shown: Boolean = false,
    ) : NativeChange {
        override fun toString(): String = "View($cipherId, $parts)"
    }

    /** A new folder: its id is the row's `folderId`, a UUID no row has. */
    class NewFolder(val folder: BitwardenFolder) : NativeChange {
        override fun toString(): String = "NewFolder(${folder.folderId})"
    }

    /** Parts of the folder [folderId]: `/name`, `/parentId`, `/hierarchyMode`. */
    class Folder(
        val folderId: String,
        val parts: List<NativePartChange>,
        val shown: Boolean = false,
    ) : NativeChange {
        override fun toString(): String = "Folder($folderId, $parts)"
    }

    /**
     * Deletes the folder [folderId]: its `/name`, so its row goes. [withItems] puts the items
     * filed in it in the trash, in the same save.
     */
    class DeleteFolder(
        val folderId: String,
        val withItems: Boolean = false,
        val shown: Boolean = false,
    ) : NativeChange {
        override fun toString(): String = "DeleteFolder($folderId, withItems=$withItems)"
    }

    /** The name of the collection [collectionId]: the part `/name` of its item of all zeros. */
    class CollectionName(
        val collectionId: String,
        val name: String,
        val shown: Boolean = false,
    ) : NativeChange {
        override fun toString(): String = "CollectionName($collectionId)"
    }
}

/**
 * A save: changes to items, views, folders and collections of one
 * account, written all or none, and the rows its writer read.
 */
class NativeSave(
    val changes: List<NativeChange>,
    val reads: List<NativeRead> = emptyList(),
    /** Identifies a failed row without including the row or its contents in a refusal. */
    internal val onCipherFailure: ((String) -> Unit)? = null,
) {
    override fun toString(): String = "NativeSave($changes, reads=$reads)"
}

/**
 * What a device works out for the item [cipherId] from the row of revision [revision]: a save
 * of its own that signs nothing, dropped if the row was written since or holds another
 * password or key.
 */
class NativeWorkedOut(
    val cipherId: String,
    val revision: Long,
    val passwordStrength: BitwardenCipher.Login.PasswordStrength? = null,
    val gpgKeyMetadata: GpgAgentKeyMetadata? = null,
) {
    override fun toString(): String = "NativeWorkedOut($cipherId, revision=$revision)"
}

/** What a save answers. Never an exception for these. */
sealed interface NativeSaveAnswer {
    /**
     * Written: the [rows] as written, each with its new revision, and the rows taken away.
     *
     * @property entries the entries it signed, in the order they were stored.
     */
    class Saved(
        val rows: NativeRowsWritten,
        val entries: List<Id>,
    ) : NativeSaveAnswer {
        override fun toString(): String = "Saved($rows, entries=${entries.size})"
    }

    /** Nothing is written; its writer reads again and decides again. */
    data class HandedBack(val reasons: List<NativeHandBack>) : NativeSaveAnswer

    /** Nothing is written, and the same save would be refused again. */
    data class Refused(
        val reason: NativeRefusal,
        val at: String? = null,
    ) : NativeSaveAnswer
}

/** Why a save is handed back. */
sealed interface NativeHandBack {
    /** The row was written since it was read, or is gone. */
    data class RowChanged(
        val kind: NativeRowKind,
        val id: String,
    ) : NativeHandBack

    /** The [paths] it changes of the row have values that are also there, which its writer did not show. */
    data class AlsoThere(
        val kind: NativeRowKind,
        val id: String,
        val paths: List<String>,
    ) : NativeHandBack
}

/** Why a save is refused. */
enum class NativeRefusal {
    /** The account is not there, or another build made it. */
    NoAccount,

    /** The device holds no `deviceAdd` of its own, or not its keys: a vault put back elsewhere. */
    NotEnrolled,

    /** The device has stopped. */
    Stopped,

    /**
     * This build is below the account's minimum version: it writes nothing,
     * and shows what it holds read-only until the app is updated.
     */
    BelowMinimum,

    /** The person has no edit in the item's collection. */
    NoEdit,

    /** The device holds no open key of the item's collection. */
    NoKey,

    /** The item, folder or collection named has no row of this account. */
    NoSuchRow,

    /** A new item's or folder's id is a row's already. */
    RowExists,

    /** The account has several collections the device may write to, and the new item names none. */
    CollectionNotNamed,

    /** An id is not a UUID. */
    NotAnId,

    /** A path is not a part of what it changes, or an element's id is not the one its value gives. */
    NotAPart,

    /** A part is named twice. */
    PathTwice,

    /** Some members of a value are changed where the account does not hold the value or cannot read it. */
    ValueNotHeld,

    /** A value does not fit one payload. */
    ValueTooLarge,

    /** One part's names do not fit one header. */
    PathTooLarge,

    /** A blob is listed by another item. */
    BlobOfAnotherItem,

    /** A file that is not sealed yet: a native row holds no file that waits. */
    FileNotSealed,

    /**
     * A kind of item, an enum's value or an alert's type that the account's format does not
     * list: the model has it, the format does not hold it yet.
     */
    NotInFormat,
}
