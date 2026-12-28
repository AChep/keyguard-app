package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountActions
import com.artemchep.keyguard.feature.auth.nativeaccount.collections
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeActions
import com.artemchep.keyguard.feature.auth.nativeaccount.syncById
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativePersonGrant
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.testModifyDatabase
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.usecase.RenameCollectionImpl
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

// TEST ONLY: the people and the collections of an account called ACCOUNT, without its statements.

internal const val ACCOUNT = "account"

/** TEST ONLY: an id that shows as [prefix] where a screen shortens it. */
internal fun idOf(prefix: String): Id = Id.parseHex(prefix.padEnd(length = 64, padChar = '0'))

internal val FAMILY = idOf("fa")
internal val TRAVEL = idOf("7a")
internal val WORK = idOf("30")

/** TEST ONLY: a person with a live grant for each of [grants], and an ended one for each of [revoked]. */
internal fun nativePerson(
    id: String,
    name: String?,
    grants: List<Pair<Id, GrantLevel>> = emptyList(),
    revoked: List<Pair<Id, GrantLevel>> = emptyList(),
    isHost: Boolean = false,
    isOwn: Boolean = false,
    active: Boolean = true,
) = NativePerson(
    id = idOf(id),
    name = name,
    isHost = isHost,
    isOwn = isOwn,
    active = active,
    devices = emptyList(),
    grants = (grants.map { it to true } + revoked.map { it to false })
        .mapIndexed { index, (grant, live) ->
            NativePersonGrant(
                id = Id.parseHex("ee0$index"),
                collection = grant.first,
                level = grant.second,
                live = live,
            )
        },
)

internal fun nativeCollection(
    id: String,
    name: String,
    accountId: String = ACCOUNT,
    readOnly: Boolean = false,
    hidden: Boolean = false,
) = DCollection(
    id = id,
    externalId = null,
    organizationId = "org",
    accountId = accountId,
    revisionDate = Instant.fromEpochSeconds(0),
    name = name,
    readOnly = readOnly,
    hidePasswords = false,
    hidden = hidden,
)

internal fun nativeCollection(
    id: Id,
    name: String,
) = nativeCollection(id.toString(), name)

/**
 * TEST ONLY: what a screen changes a collection of [this] device's account with, by the
 * [collections] as the app lists them; a sync does what [sync] does.
 */
internal fun SyncDevice.collectionChanges(
    actions: NativeAccountActions = nativeActions(),
    collections: Flow<List<DCollection>> = collections(),
    syncLimit: Duration = 30.seconds,
    sync: suspend () -> Unit = {},
) = NativeCollectionChanges(
    actions = actions,
    collections = collections,
    rename = RenameCollectionImpl(
        modifyDatabase = testModifyDatabase(manager),
        nativeSave = NativeAccountSave(manager, testNativeCrypto, clock, sessions, snapshots),
    ),
    syncById = syncById(sync),
    syncLimit = syncLimit,
)
