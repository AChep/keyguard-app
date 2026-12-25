package com.artemchep.keyguard.feature.nativeaccount.chain

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.HeaderAuthority
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Settings

/**
 * The collection [header] is of, by its `auth`: a `create`
 * names its own collection, and the statement that made a person names that person's private
 * part. A `grant` names its collection, and one that names a private part names none. Null
 * while the device does not hold the `auth`.
 */
fun Holdings.collectionOf(header: HeaderAuthority): Id? = collectionOfAuth(header.auth)

/** The collection of the entries whose `auth` is [auth], see [collectionOf]: every entry of a chain is of one. */
fun Holdings.collectionOfAuth(auth: Id): Id? = when (val held = statement(auth)) {
    null -> null

    is Create, is Genesis, is PersonAdd -> held.id

    is Grant, is Purge, is CollectionDelete -> held.collection.takeIf { privatePartOf(it) == null }

    is Settings, is PersonRemove, is Rename, is Revoke, is Rekey,
    is DeviceAdd, is DeviceRemove, is DeviceCut, is CutPage,
    -> null
}

/**
 * The `deviceAdd` of the header's `dev` signed it, and its `auth` lets that device's person
 * write: a `create` the host, a `grant` of edit its person, the statement that made a
 * person that person.
 */
fun isSignedAndAllowed(
    header: HeaderAuthority,
    holdings: Holdings,
): Boolean {
    val device = holdings.statement(header.device) as? DeviceAdd
    val auth = holdings.statement(header.auth)
    if (device == null || !header.signed) return false
    return when (auth) {
        is Create -> device.by == holdings.host

        is Genesis, is PersonAdd -> device.by == auth.id

        is Grant -> auth.person == device.by && auth.level == GrantLevel.Edit

        null, is Settings, is PersonRemove, is Rename, is Revoke, is Rekey, is Purge,
        is CollectionDelete, is DeviceAdd, is DeviceRemove, is DeviceCut, is CutPage,
        -> false
    }
}

/**
 * For an entry of a private part, its person's key signed the
 * `deviceAdd` of its `dev`, whether or not that `deviceAdd` still counts.
 */
fun isSignedInPrivatePart(
    header: HeaderAuthority,
    holdings: Holdings,
): Boolean {
    val part = holdings.privatePartOf(holdings.collectionOf(header)) ?: return false
    val device = holdings.statement(header.device)
    return device is DeviceAdd && device.by == part
}

/** A private part also accepts its person's device when its add is kept beside a header. */
internal fun isSignedByWhatIsHeld(
    header: HeaderAuthority,
    holdings: Holdings,
    state: AccountState,
): Boolean = header.device in state.counting ||
    (header.device in holdings.keptBeside && isSignedInPrivatePart(header, holdings))

/**
 * `true` if the device holds the key [header]'s `gen` names, as a key of the header's
 * collection, and the header's `auth` counts (no header is held without its key).
 */
fun holdsKeyOf(
    header: HeaderAuthority,
    holdings: Holdings,
    state: AccountState,
    keys: KeyState,
): Boolean = header.auth in state.counting && keys.holds(holdings.collectionOf(header), header.key)
