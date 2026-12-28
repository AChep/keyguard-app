@file:Suppress("ReturnCount") // A reader stops at the first field it cannot read: the statement is malformed then.

package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.CutFragment
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.CutReference
import com.artemchep.keyguard.feature.nativeaccount.model.CutScope
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.model.VaultIconChange

// The kinds of format 1, each with the keys of its fields,
// how it is read and written, and the typed value of the rules it gives.

private const val TYPE = 10
private const val SIGN_KEY = 11
private const val SEAL_KEY = 12
private const val NAME = 13
private const val VERSION = 14
private const val KIT = 15
private const val PERSON = 16
private const val LAST = 17
private const val CUTS = 18
private const val KEYS = 19
private const val COLLECTION = 20
private const val LEVEL = 21
private const val GRANT = 22
private const val ITEMS = 23
private const val DEVICE = 24
private const val LOST = 25
private const val SESSION_KEY = 26
private const val PQ_SIGN_KEY = 30
private const val PAGE_TAIL = 32
private const val PAGE_COUNT = 34
private const val PAGE_SCOPE = 36
private const val PAGE_TARGET = 38
private const val PAGE_INDEX = 40
private const val PAGE_PREVIOUS = 42

// Odd: fields added within format 1, which a build that does not know them ignores.
private const val LABEL = 27
private const val PLATFORM = 29
private const val VAULT_ICON = 31

private const val CUT_DEV = 1
private const val CUT_AUTH = 2
private const val CUT_ENTRIES = 3
private val CUT_FIELDS = setOf(CUT_DEV, CUT_AUTH, CUT_ENTRIES)

private const val TYPE_PRIVATE = 1uL
private const val TYPE_SHAREABLE = 2uL
private const val LEVEL_VIEW = 1uL
private const val LEVEL_EDIT = 2uL

/** An Ed25519 public key. */
internal const val SIGN_KEY_SIZE = 32

/** What `kit` holds: `H("kit-key", …)`. */
internal const val KIT_SIZE = 32

/** The most bytes of a device's `label`, as UTF-8: as many as a name record's name. */
internal const val LABEL_LIMIT = NAME_LIMIT

/** The most bytes of a device's `platform`, as UTF-8. */
internal const val PLATFORM_LIMIT = 32

/** `true` if [label] and [platform], each where given, are within their limits. */
internal fun deviceTextFits(
    label: String?,
    platform: String?,
): Boolean = (label?.encodeToByteArray()?.size ?: 0) <= LABEL_LIMIT &&
    (platform?.encodeToByteArray()?.size ?: 0) <= PLATFORM_LIMIT

/**
 * The fields of one kind of statement, as written: what the kind adds to
 * the fields of every statement.
 */
sealed class KindFields {
    internal abstract val layout: KindLayout

    /** Its keys part, in the kinds that carry one. */
    internal open val keysPart: KeysFields? get() = null

    /** The fields this kind adds to a body, for writing. */
    internal abstract fun toCbor(): List<Pair<Int, CborItem?>>

    /** The value the rules read: [base] for every statement, [keys] as the format reads them. */
    internal abstract fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement
}

/**
 * How one kind is read: its number, the keys of its fields, and its fields from the body. A
 * key of the body that is neither here nor one of every statement is unknown in this kind.
 */
internal abstract class KindLayout(
    val kind: Int,
    val fields: Set<Int>,
) {
    abstract fun read(
        findings: Findings,
        body: Fields,
    ): KindFields?
}

/** The kinds of format 1. A kind not here makes a statement of format 1 malformed. */
internal val KIND_LAYOUTS: Map<Int, KindLayout> = listOf(
    GenesisFields, SettingsFields, PersonAddFields, PersonRemoveFields, RenameFields,
    CreateFields, GrantFields, RevokeFields, RekeyFields, PurgeFields,
    CollectionDeleteFields, DeviceAddFields, DeviceRemoveFields, DeviceCutFields, CutPageFields,
).associateBy { it.kind }

/**
 * Kind 1, `genesis`: makes the account, of [type], and its host, whose keys and name it carries.
 * [pqSignKey] is the host's ML-DSA-65 key, which their signatures need beside [signKey].
 */
data class GenesisFields(
    val type: AccountType,
    val signKey: PublicBytes,
    val sealKey: PublicBytes,
    val name: Id,
    val version: ULong,
    val kit: PublicBytes,
    val pqSignKey: PublicBytes,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    /** The keys the person's signatures are checked under. */
    val publicKey: PersonPublicKey get() = PersonPublicKey(signKey, pqSignKey)

    override fun toCbor() = listOf(
        TYPE to CborUInt(if (type == AccountType.Private) TYPE_PRIVATE else TYPE_SHAREABLE),
        SIGN_KEY to signKey.cbor(),
        SEAL_KEY to sealKey.cbor(),
        NAME to name.cbor(),
        VERSION to CborUInt(version),
        KIT to kit.cbor(),
        PQ_SIGN_KEY to pqSignKey.cbor(),
    )

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = Genesis(base, type, version)

    internal companion object : KindLayout(
        kind = 1,
        fields = setOf(TYPE, SIGN_KEY, SEAL_KEY, NAME, VERSION, KIT, PQ_SIGN_KEY),
    ) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = GenesisFields(
            type = when (body.uint(TYPE) ?: return null) {
                TYPE_PRIVATE -> AccountType.Private
                TYPE_SHAREABLE -> AccountType.Shareable
                else -> return findings.malformed("statement: field $TYPE is not a type")
            },
            signKey = body.publicBytes(SIGN_KEY, SIGN_KEY_SIZE) ?: return null,
            sealKey = body.publicBytes(SEAL_KEY, SEALING_KEY_SIZE) ?: return null,
            name = body.id(NAME) ?: return null,
            version = body.uint(VERSION) ?: return null,
            kit = body.publicBytes(KIT, KIT_SIZE) ?: return null,
            pqSignKey = body.publicBytes(PQ_SIGN_KEY, PQ_SIGN_KEY_SIZE) ?: return null,
        )
    }
}

/** Kind 2, `settings`: the minimum version and an optional shared icon decision. */
data class SettingsFields(
    val version: ULong,
    val icon: VaultIconChange? = null,
) : KindFields() {
    init {
        require(icon?.record == null || icon.record.toByteArray().size == ID_SIZE)
    }

    override val layout: KindLayout get() = Companion

    override fun toCbor() = listOf(
        VERSION to CborUInt(version),
        VAULT_ICON to icon?.let { CborBytes(it.record?.toByteArray() ?: byteArrayOf()) },
    )

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = Settings(base, version, icon)

    internal companion object : KindLayout(kind = 2, fields = setOf(VERSION, VAULT_ICON)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? {
            // Ignore unusable optional metadata, just as an older reader does. It
            // must never change whether a minimum-version statement counts.
            val bytes = (body.optionalItem(VAULT_ICON) as? CborBytes)?.value
            val icon = when (bytes?.size) {
                0 -> VaultIconChange(null)
                ID_SIZE -> VaultIconChange(Id.of(bytes))
                else -> null
            }
            return body.uint(VERSION)?.let { SettingsFields(it, icon) }
        }
    }
}

/**
 * Kind 3, `personAdd`: makes a person, with their keys and name. [pqSignKey] is the person's
 * ML-DSA-65 key, which their signatures need beside [signKey].
 */
data class PersonAddFields(
    val signKey: PublicBytes,
    val sealKey: PublicBytes,
    val name: Id,
    val kit: PublicBytes,
    val pqSignKey: PublicBytes,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    /** The keys the person's signatures are checked under. */
    val publicKey: PersonPublicKey get() = PersonPublicKey(signKey, pqSignKey)

    override fun toCbor() = listOf(
        SIGN_KEY to signKey.cbor(),
        SEAL_KEY to sealKey.cbor(),
        NAME to name.cbor(),
        KIT to kit.cbor(),
        PQ_SIGN_KEY to pqSignKey.cbor(),
    )

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = PersonAdd(base)

    internal companion object : KindLayout(kind = 3, fields = setOf(SIGN_KEY, SEAL_KEY, NAME, KIT, PQ_SIGN_KEY)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = PersonAddFields(
            signKey = body.publicBytes(SIGN_KEY, SIGN_KEY_SIZE) ?: return null,
            sealKey = body.publicBytes(SEAL_KEY, SEALING_KEY_SIZE) ?: return null,
            name = body.id(NAME) ?: return null,
            kit = body.publicBytes(KIT, KIT_SIZE) ?: return null,
            pqSignKey = body.publicBytes(PQ_SIGN_KEY, PQ_SIGN_KEY_SIZE) ?: return null,
        )
    }
}

/** Kind 4, `personRemove`: removes [person] for good. */
data class PersonRemoveFields(
    val person: Id,
    val last: List<Id>,
    val cuts: List<CutOff>,
    val keys: KeysFields,
    val pages: CutReference? = null,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    override val keysPart: KeysFields get() = keys

    override fun toCbor() = listOf(
        PERSON to person.cbor(),
        LAST to cborIds(last),
        CUTS to cuts.cbor(),
        PAGE_TAIL to pages?.tail?.cbor(),
        PAGE_COUNT to pages?.count?.let(::CborUInt),
        KEYS to keys.toCbor(),
    )

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = PersonRemove(base, person, last.toSet(), cuts.toModel(), keys, pages)

    internal companion object : KindLayout(kind = 4, fields = setOf(PERSON, LAST, CUTS, KEYS, PAGE_TAIL, PAGE_COUNT)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = PersonRemoveFields(
            person = body.id(PERSON) ?: return null,
            last = body.ids(LAST),
            cuts = findings.cuts(body),
            pages = findings.reference(body),
            keys = findings.keys(body, inCreate = false) ?: return null,
        )
    }
}

/** Kind 5, `rename`: a person's name. */
data class RenameFields(
    val person: Id,
    val name: Id,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    override fun toCbor() = listOf(PERSON to person.cbor(), NAME to name.cbor())

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = Rename(base)

    internal companion object : KindLayout(kind = 5, fields = setOf(PERSON, NAME)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = RenameFields(
            person = body.id(PERSON) ?: return null,
            name = body.id(NAME) ?: return null,
        )
    }
}

/** Kind 6, `create`: makes a collection, with its first key. */
data class CreateFields(val keys: KeysFields) : KindFields() {
    override val layout: KindLayout get() = Companion

    override val keysPart: KeysFields get() = keys

    override fun toCbor() = listOf(KEYS to keys.toCbor())

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = Create(base, keys)

    internal companion object : KindLayout(kind = 6, fields = setOf(KEYS)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = findings.keys(body, inCreate = true)?.let(::CreateFields)
    }
}

/** Kind 7, `grant`: a grant of [collection] to [person], to view or to edit. */
data class GrantFields(
    val collection: Id,
    val person: Id,
    val level: GrantLevel,
    val keys: KeysFields,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    override val keysPart: KeysFields get() = keys

    override fun toCbor() = listOf(
        COLLECTION to collection.cbor(),
        PERSON to person.cbor(),
        LEVEL to CborUInt(if (level == GrantLevel.View) LEVEL_VIEW else LEVEL_EDIT),
        KEYS to keys.toCbor(),
    )

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = Grant(base, collection, person, level, keys)

    internal companion object : KindLayout(kind = 7, fields = setOf(COLLECTION, PERSON, LEVEL, KEYS)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = GrantFields(
            collection = body.id(COLLECTION) ?: return null,
            person = body.id(PERSON) ?: return null,
            level = when (body.uint(LEVEL) ?: return null) {
                LEVEL_VIEW -> GrantLevel.View
                LEVEL_EDIT -> GrantLevel.Edit
                else -> return findings.malformed("statement: field $LEVEL is not a level")
            },
            keys = findings.keys(body, inCreate = false) ?: return null,
        )
    }
}

/** Kind 8, `revoke`: revokes [grant] for good. */
data class RevokeFields(
    val grant: Id,
    val cuts: List<CutOff>,
    val keys: KeysFields,
    val pages: CutReference? = null,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    override val keysPart: KeysFields get() = keys

    override fun toCbor() = listOf(
        GRANT to grant.cbor(),
        CUTS to cuts.cbor(),
        PAGE_TAIL to pages?.tail?.cbor(),
        PAGE_COUNT to pages?.count?.let(::CborUInt),
        KEYS to keys.toCbor(),
    )

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = Revoke(base, grant, cuts.toModel(), keys, pages)

    internal companion object : KindLayout(kind = 8, fields = setOf(GRANT, CUTS, KEYS, PAGE_TAIL, PAGE_COUNT)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = RevokeFields(
            grant = body.id(GRANT) ?: return null,
            cuts = findings.cuts(body),
            pages = findings.reference(body),
            keys = findings.keys(body, inCreate = false) ?: return null,
        )
    }
}

/** Kind 9, `rekey`: keys and keyboxes, and nothing else. */
data class RekeyFields(val keys: KeysFields) : KindFields() {
    override val layout: KindLayout get() = Companion

    override val keysPart: KeysFields get() = keys

    override fun toCbor() = listOf(KEYS to keys.toCbor())

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = Rekey(base, keys)

    internal companion object : KindLayout(kind = 9, fields = setOf(KEYS)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = findings.keys(body, inCreate = false)?.let(::RekeyFields)
    }
}

/** Kind 10, `purge`: deletes [items], 16-byte ids, of [collection] for good. */
data class PurgeFields(
    val collection: Id,
    val items: List<Id>,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    override fun toCbor() = listOf(COLLECTION to collection.cbor(), ITEMS to cborIds(items))

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = Purge(base, collection, items.toSet())

    internal companion object : KindLayout(kind = 10, fields = setOf(COLLECTION, ITEMS)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = PurgeFields(
            collection = body.id(COLLECTION) ?: return null,
            items = body.ids(ITEMS, ITEM_ID_SIZE),
        )
    }
}

/** Kind 11, `collectionDelete`: deletes [collection] for good. */
data class CollectionDeleteFields(val collection: Id) : KindFields() {
    override val layout: KindLayout get() = Companion

    override fun toCbor() = listOf(COLLECTION to collection.cbor())

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = CollectionDelete(base, collection)

    internal companion object : KindLayout(kind = 11, fields = setOf(COLLECTION)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = body.id(COLLECTION)?.let(::CollectionDeleteFields)
    }
}

/**
 * Kind 12, `deviceAdd`: makes a device, with its signing keys and its session key, and what
 * people read of it: its [label] and its [platform], each null where the body carries none.
 * [pqSignKey] is the device's ML-DSA-65 key, made of its signing seed:
 * with [signKey], the keys its `deviceSig` is checked under. Both of [label] and [platform] are
 * odd fields: one of another type, or over its limit ([LABEL_LIMIT], [PLATFORM_LIMIT]), reads as
 * absent, and the statement is not malformed for it. Each is kept as it
 * came, so that the body written of these fields is the one read.
 */
data class DeviceAddFields(
    val signKey: PublicBytes,
    val sessionKey: PublicBytes,
    val pqSignKey: PublicBytes,
    val label: String? = null,
    val platform: String? = null,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    /** The keys the device's `deviceSig` is checked under. */
    val publicKey: PersonPublicKey get() = PersonPublicKey(signKey, pqSignKey)

    override fun toCbor() = listOf(
        SIGN_KEY to signKey.cbor(),
        SESSION_KEY to sessionKey.cbor(),
        LABEL to label?.let(::CborText),
        PLATFORM to platform?.let(::CborText),
        PQ_SIGN_KEY to pqSignKey.cbor(),
    )

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = DeviceAdd(base, deviceSigned, signKey, label, platform)

    internal companion object : KindLayout(
        kind = KIND_DEVICE_ADD,
        fields = setOf(SIGN_KEY, SESSION_KEY, LABEL, PLATFORM, PQ_SIGN_KEY),
    ) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = DeviceAddFields(
            signKey = body.publicBytes(SIGN_KEY, SIGN_KEY_SIZE) ?: return null,
            sessionKey = body.publicBytes(SESSION_KEY, SEALING_KEY_SIZE) ?: return null,
            pqSignKey = body.publicBytes(PQ_SIGN_KEY, PQ_SIGN_KEY_SIZE) ?: return null,
            label = body.ignorableText(LABEL, LABEL_LIMIT),
            platform = body.ignorableText(PLATFORM, PLATFORM_LIMIT),
        )
    }
}

/** Kind 13, `deviceRemove`: removes [device] for good; [lost] is written `true`, or left out. */
data class DeviceRemoveFields(
    val device: Id,
    val lost: Boolean,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    override fun toCbor() = listOf(DEVICE to device.cbor(), LOST to CborBool(true).takeIf { lost })

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = DeviceRemove(base, device, lost)

    internal companion object : KindLayout(kind = 13, fields = setOf(DEVICE, LOST)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = DeviceRemoveFields(
            device = body.id(DEVICE) ?: return null,
            lost = when (body.optionalBool(LOST)) {
                null -> false
                true -> true
                false -> return findings.malformed("statement: field $LOST is false, which is left out instead")
            },
        )
    }
}

/** Kind 14, `deviceCut`: the host removes [device] for good. */
data class DeviceCutFields(
    val device: Id,
    val cuts: List<CutOff>,
    val pages: CutReference? = null,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    override fun toCbor() = listOf(
        DEVICE to device.cbor(),
        CUTS to cuts.cbor(),
        PAGE_TAIL to pages?.tail?.cbor(),
        PAGE_COUNT to pages?.count?.let(::CborUInt),
    )

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = DeviceCut(base, device, cuts.toModel(), pages)

    internal companion object : KindLayout(kind = 14, fields = setOf(DEVICE, CUTS, PAGE_TAIL, PAGE_COUNT)) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? = DeviceCutFields(
            device = body.id(DEVICE) ?: return null,
            cuts = findings.cuts(body),
            pages = findings.reference(body),
        )
    }
}

/** The kind of a `deviceAdd`, the one statement with two signatures. */
internal const val KIND_DEVICE_ADD = 12

private fun Findings.reference(body: Fields): CutReference? {
    val tail = body.optionalId(PAGE_TAIL)
    if (tail == null && body.optionalItem(PAGE_COUNT) == null) return null
    if (tail == null || body.optionalItem(CUTS) != null || body.optionalItem(LAST) != null) {
        return malformed("removal: expected either inline evidence or one page reference")
    }
    val count = body.uint(PAGE_COUNT) ?: return null
    if (count == 0uL) return malformed("removal: empty page sequence")
    return CutReference(tail, count)
}

/** Kind 16. A page may arrive independently of the removal and never grants authority. */
data class CutPageFields(
    val scope: CutScope,
    val target: Id,
    val index: ULong,
    val previous: Id?,
    val last: List<Id>,
    val cuts: List<CutOff>,
) : KindFields() {
    override val layout: KindLayout get() = Companion

    override fun toCbor() = listOf(
        PAGE_SCOPE to CborUInt(scope.kind),
        PAGE_TARGET to target.cbor(),
        PAGE_INDEX to CborUInt(index),
        PAGE_PREVIOUS to previous?.cbor(),
        LAST to cborIds(last),
        CUTS to cuts.cbor(),
    )

    override fun toModel(
        base: StatementBase,
        keys: KeysPart,
        deviceSigned: Boolean,
    ): Statement = CutPage(
        base,
        scope,
        target,
        index,
        previous,
        last,
        cuts.map { CutFragment(ChainId(it.dev, it.auth), it.entries) },
    )

    internal companion object : KindLayout(
        kind = 16,
        fields = setOf(PAGE_SCOPE, PAGE_TARGET, PAGE_INDEX, PAGE_PREVIOUS, LAST, CUTS),
    ) {
        override fun read(
            findings: Findings,
            body: Fields,
        ): KindFields? {
            val code = body.uint(PAGE_SCOPE) ?: return null
            val scope = CutScope.entries.singleOrNull { it.kind == code }
                ?: return findings.malformed("cut page: unknown target kind")
            val target = body.id(PAGE_TARGET) ?: return null
            val index = body.uint(PAGE_INDEX) ?: return null
            val previous = body.optionalId(PAGE_PREVIOUS)
            val last = body.ids(LAST)
            val cuts = findings.cuts(body)
            if ((index == 0uL) != (previous == null)) return findings.malformed("cut page: wrong predecessor")
            if (scope != CutScope.Person && last.isNotEmpty()) return findings.malformed("cut page: unexpected last")
            if (last.isEmpty() && cuts.isEmpty()) return findings.malformed("cut page: empty")
            if (cuts.any { it.entries.isEmpty() }) return findings.malformed("cut page: empty fragment")
            return CutPageFields(scope, target, index, previous, last, cuts)
        }
    }
}

/**
 * A cut-off: `{ 1 dev, 2 auth, 3 entries }`, the chain of [dev] under
 * [auth], and the [entries] it names.
 */
data class CutOff(
    val dev: Id,
    val auth: Id,
    val entries: List<Id>,
)

/** The keys part of a statement: absent where it holds nothing. */
private fun Findings.keys(
    body: Fields,
    inCreate: Boolean,
): KeysFields? {
    val item = body.optionalItem(KEYS) ?: return KeysFields.None
    return keysFields(item, inCreate)
}

private fun Findings.cuts(body: Fields): List<CutOff> = body.maps(CUTS).mapNotNull { map ->
    val cut = Fields(this, map, "cut-off", CUT_FIELDS)
    CutOff(
        dev = cut.id(CUT_DEV) ?: return@mapNotNull null,
        auth = cut.id(CUT_AUTH) ?: return@mapNotNull null,
        entries = cut.ids(CUT_ENTRIES),
    )
}

private fun List<CutOff>.cbor(): CborList = CborList(
    map { cut ->
        cborMap(
            CUT_DEV to cut.dev.cbor(),
            CUT_AUTH to cut.auth.cbor(),
            CUT_ENTRIES to cborIds(cut.entries),
        )
    },
)

/**
 * Two cut-offs for one chain in one statement both apply: each is kept,
 * and a chain is judged by each, as by the cut-offs of two statements.
 */
private fun List<CutOff>.toModel(): Map<ChainId, List<Set<Id>>> =
    groupBy({ ChainId(it.dev, it.auth) }, { it.entries.toSet() })

internal fun Id.cbor(): CborBytes = CborBytes(toByteArray())

internal fun PublicBytes.cbor(): CborBytes = CborBytes(toByteArray())
