package com.artemchep.keyguard.feature.nativeaccount.model

import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes

/**
 * What every statement carries.
 *
 * @property id the statement's id, the hash of the whole signed statement.
 * @property by the person whose key signs. A `genesis` carries none: it makes its own person,
 * so here it is the `genesis` itself.
 * @property n one more than the highest `n` among that person's statements its signer held.
 * @property prev that person's statements its signer held that none of them names in `prev`.
 * @property personSigned whether the signature checked under the key of [by].
 */
data class StatementBase(
    val id: Id,
    val by: Id,
    val n: ULong,
    val prev: Set<Id>,
    val personSigned: Boolean,
)

/** One signed fact about people, devices, collections or grants. */
sealed interface Statement {
    val base: StatementBase

    val id: Id get() = base.id

    val by: Id get() = base.by

    val personSigned: Boolean get() = base.personSigned
}

/** A statement whose fields name a collection: a `grant`, a `purge` or a `collectionDelete`. */
sealed interface NamesCollection : Statement {
    val collection: Id
}

/** A statement whose keys part is read: `create`, `grant`, `revoke`, `personRemove`, `rekey`. */
sealed interface CarriesKeys : Statement {
    val keys: KeysPart
}

/** A removal that carries cut-offs: `revoke`, `deviceCut`, `personRemove`. */
sealed interface CarriesCutOffs : Statement {
    /** Present on the wire for a paged cut, cleared only in the fully resolved account view. */
    val pages: CutReference?

    /**
     * The entries each cut-off names, by the chain it is of: each cut-off on its own. Two
     * cut-offs for one chain in one statement both apply, as those of two statements do.
     */
    val cuts: Map<ChainId, List<Set<Id>>>
}

/**
 * Makes the account, of [type], and its host.
 *
 * @property version the account's first minimum version.
 */
data class Genesis(
    override val base: StatementBase,
    val type: AccountType,
    val version: ULong,
) : Statement

/**
 * The host can raise the minimum to [version] and independently update the shared [icon].
 * A version at or below the current minimum leaves that minimum unchanged.
 */
data class Settings(
    override val base: StatementBase,
    val version: ULong,
    val icon: VaultIconChange? = null,
) : Statement

/** An absent change preserves the current icon. An explicit null record clears it. */
data class VaultIconChange(val record: Id?)

/** Makes a person, a guest of the host. */
data class PersonAdd(override val base: StatementBase) : Statement

/**
 * Removes [person] for good.
 *
 * @property last the removed person's `deviceAdd` statements that still count.
 */
data class PersonRemove(
    override val base: StatementBase,
    val person: Id,
    val last: Set<Id>,
    override val cuts: Map<ChainId, List<Set<Id>>>,
    override val keys: KeysPart,
    override val pages: CutReference? = null,
) : CarriesCutOffs,
    CarriesKeys

/**
 * The host names a new name record for a person.
 * The store reads the person and record id from the signed fields and selects
 * the rename with the highest `n`, breaking ties by highest statement id.
 */
data class Rename(override val base: StatementBase) : Statement

/** Makes a collection, with its first key. */
data class Create(
    override val base: StatementBase,
    override val keys: KeysPart,
) : CarriesKeys

/** Makes a grant of [collection] to [person], to view or to edit. */
data class Grant(
    override val base: StatementBase,
    override val collection: Id,
    val person: Id,
    val level: GrantLevel,
    override val keys: KeysPart,
) : NamesCollection,
    CarriesKeys

/** Revokes [grant] for good. */
data class Revoke(
    override val base: StatementBase,
    val grant: Id,
    override val cuts: Map<ChainId, List<Set<Id>>>,
    override val keys: KeysPart,
    override val pages: CutReference? = null,
) : CarriesCutOffs,
    CarriesKeys

/** Carries keys and keyboxes, and nothing else. */
data class Rekey(
    override val base: StatementBase,
    override val keys: KeysPart,
) : CarriesKeys

/** Deletes [items] of [collection] for good. */
data class Purge(
    override val base: StatementBase,
    override val collection: Id,
    val items: Set<Id>,
) : NamesCollection

/** Deletes [collection] for good. */
data class CollectionDelete(
    override val base: StatementBase,
    override val collection: Id,
) : NamesCollection

/**
 * Makes a device of the person in `by`.
 *
 * @property deviceSigned whether the new device's own signature checked under its signing key.
 * @property signKey the device's public signing key, as the statement's bytes carry it: what
 * its entries are checked against, and what its own writer checks them against. Null for a
 * statement not read from bytes.
 * @property label the device's label, as the statement's bytes carry it, for people to read;
 * null where they carry none. Its signers vouch for it; nothing checks what it says.
 * @property platform the device's platform, as [label] is.
 */
data class DeviceAdd(
    override val base: StatementBase,
    val deviceSigned: Boolean,
    val signKey: PublicBytes?,
    val label: String?,
    val platform: String?,
) : Statement

/**
 * Removes [device], a device of the signer's, for good.
 *
 * @property lost the device is reported lost.
 */
data class DeviceRemove(
    override val base: StatementBase,
    val device: Id,
    val lost: Boolean,
) : Statement

/** The host removes [device], anyone's, for good. */
data class DeviceCut(
    override val base: StatementBase,
    val device: Id,
    override val cuts: Map<ChainId, List<Set<Id>>>,
    override val pages: CutReference? = null,
) : CarriesCutOffs

/** What a grant lets its person do. */
enum class GrantLevel {
    View,
    Edit,
}

/**
 * The keys part of a host's statement.
 *
 * @property declarations the new keys, in the statement's order.
 * @property boxes the keyboxes, in the statement's order.
 */
data class KeysPart(
    val declarations: List<KeyDeclaration>,
    val boxes: List<Keybox>,
) {
    companion object {
        val Empty = KeysPart(emptyList(), emptyList())
    }
}

/**
 * A new key of [collection], named by the hash of its record, [key].
 *
 * @property after the removals of its collection that its signer held: they do not close it.
 */
data class KeyDeclaration(
    val collection: Id,
    val key: Id,
    val after: Set<Id>,
)

/** The secrets of [keys], named by their hashes, sealed to [person]. */
data class Keybox(
    val person: Id,
    val keys: Set<Id>,
)
