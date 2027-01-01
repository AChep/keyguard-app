// One file for the account's screen's way in to a native account's removals, copies and kit.
@file:Suppress("TooManyFunctions")

package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import arrow.core.Either
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.AccountItemIds
import com.artemchep.keyguard.feature.auth.nativeaccount.activity.NativeActivityRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeAccountDevicesRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.review.NativeReviewRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.storage.NativeStorageRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeStorageBar
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.nativeStorageState
import com.artemchep.keyguard.feature.auth.nativeaccount.verify.NativeAccountVerifyRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.confirmation.awaitConfirmationDialog
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.createElevatedAccessVerify
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.runVerified
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesStack
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.PAIRING_STATEMENTS_COUNT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.pair.PAIRING_STATEMENTS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingSize
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.provider.keyguard.keyguardPlatformName
import com.artemchep.keyguard.provider.nativeaccount.hasSupportedFormat
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalMark
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalPreview
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopyDiscard
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKitShowAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWaitingKit
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativeKeptCollection
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeerPresence
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeopleNow
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorage
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.provider.nativeaccount.people.NativeThisDevice
import com.artemchep.keyguard.provider.nativeaccount.people.NativeVaultFingerprint
import com.artemchep.keyguard.provider.nativeaccount.people.NativeVaultFingerprints
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.continue_
import com.artemchep.keyguard.res.native_approve_methods
import com.artemchep.keyguard.res.native_password_finishing
import com.artemchep.keyguard.res.native_password_repair
import com.artemchep.keyguard.res.native_removal_pending
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Instant

/** What the actions of a native account on the account's screen, and on its devices screen, run with. */
internal class NativeAccountActions(
    val accountId: String,
    val people: NativeAccountPeople,
    val host: NativeHostStatements,
    /** Without it, no recovery code is offered. */
    val kit: NativeWaitingKit?,
    /** Without it, no kept copy is listed. */
    val discard: NativeKeptCopyDiscard?,
    val formatDate: (Instant) -> String,
    val confirmationRouteFactory: ConfirmationRouteFactory,
    /** Without it, no device shows as connected, or when it was last seen. */
    val presence: Flow<Map<Id, NativePeerPresence>>? = null,
    val peopleNow: Flow<NativePeopleNow> = people.peopleNow(accountId),
    /** Without it, no fingerprint of the vault is offered. */
    val fingerprints: NativeVaultFingerprints? = null,
    /** Without it, what the account takes on this device is not shown. */
    val storage: NativeStorageUsage? = null,
    /** A day alone, without the time: when the recovery kit was saved. */
    val formatDay: (Instant) -> String = formatDate,
)

/**
 * The items of [NativeAccountOffers] on the account's screen: [devices], the one row that opens
 * the devices screen, [kept] and [storage], the one row of what the account takes on this device,
 * have sections of their own. [security] goes in the security section. [notice] explains
 * whether the account needs a newer reader or is open read-only below the signed minimum.
 */
internal data class NativeAccountItems(
    val devices: List<VaultViewItem> = emptyList(),
    val kept: List<VaultViewItem> = emptyList(),
    val security: List<VaultViewItem.Action> = emptyList(),
    val helpRecover: FlatItemAction? = null,
    val storage: List<VaultViewItem> = emptyList(),
    val notice: VaultViewItem? = null,
    val pairingWarnings: List<VaultViewItem.Label> = emptyList(),
    val canEditIcon: Boolean = false,
) {
    val tooOld: Boolean get() = notice != null
}

/** What a screen reads of the devices of a native account: its [people], [thisDevice], and the others' [presence]. */
internal data class NativeDevicesNow(
    val people: List<NativePerson>,
    val thisDevice: NativeThisDevice?,
    val presence: Map<Id, NativePeerPresence>,
)

/** The devices of the native account of [actions], each time they, or how this device reaches them, change. */
internal fun nativeDevicesNowFlow(actions: NativeAccountActions): Flow<NativeDevicesNow> = combine(
    actions.peopleNow,
    actions.presence ?: flowOf(emptyMap()),
) { now, presence -> NativeDevicesNow(now.people, now.thisDevice, presence) }

/** The items of the native account of [actions], as its token, its people, copies, code and storage change. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun RememberStateFlowScope.nativeAccountItemsFlow(
    actions: NativeAccountActions,
    tokenFlow: Flow<NativeAccountToken?>,
): Flow<NativeAccountItems> = tokenFlow
    .distinctUntilChanged()
    .flatMapLatest { token ->
        if (token == null) return@flatMapLatest flowOf(NativeAccountItems())
        if (!token.hasSupportedFormat) {
            val notice = VaultViewItem.Label(
                id = "native_reader_required",
                text = AnnotatedString(translate(Res.string.native_account_reader_required)),
                error = true,
            )
            return@flatMapLatest flowOf(NativeAccountItems(notice = notice))
        }
        val accountId = actions.accountId
        val kept = if (actions.discard != null) actions.people.keptCopies(accountId) else flowOf(emptyList())
        val waits = actions.kit?.waits(accountId) ?: flowOf(false)
        val fingerprint = actions.fingerprints?.fingerprint(accountId) ?: flowOf(null)
        val storage = actions.storage?.usage(accountId)?.onStart { emit(null) } ?: flowOf(null)
        combine(
            nativeDevicesNowFlow(actions),
            kept,
            waits,
            fingerprint,
            storage,
        ) { now, keptList, kitWaits, vaultFingerprint, stored ->
            val offers = nativeAccountOffers(token, now.people, now.thisDevice, keptList, kitWaits)
            val own = nativeOwnDevices(now.people, now.thisDevice, offers)
            // Storage management needs a local device.
            val storageItem = stored?.takeIf { own != null }
                ?.let { nativeStorageItem(actions, it) }
            nativeAccountItems(actions, token, offers, own, now.presence, vaultFingerprint)
                .copy(
                    storage = listOfNotNull(storageItem),
                    canEditIcon = own?.thisDevice?.active == true && !offers.tooOld,
                    pairingWarnings = buildList {
                        if (now.thisDevice?.pendingCuts == true) {
                            add(
                                VaultViewItem.Label(
                                    id = "native_removal_pending",
                                    text = AnnotatedString(translate(Res.string.native_removal_pending)),
                                    error = false,
                                ),
                            )
                        }
                        if (own != null && token.awaitingFirstContact(now.presence)) {
                            add(
                                VaultViewItem.Label(
                                    id = "native_first_contact",
                                    text = AnnotatedString(
                                        firstSyncText(token),
                                    ),
                                    error = false,
                                ),
                            )
                        }
                        if (own?.signs == true && stored != null) {
                            addAll(nativePairingWarnings(stored, offers.helpsRecover))
                        }
                    },
                )
        }
    }

internal suspend fun RememberStateFlowScope.firstSyncText(token: NativeAccountToken): String {
    val sender = token.invitation?.deviceName ?: return translate(Res.string.native_pair_awaiting_confirmation_text)
    return translate(firstSyncGuidance(token.relayStorage), sender)
}

/** How the first items arrive after joining, with or without relay [storage] for the vault. */
internal fun firstSyncGuidance(storage: Boolean) =
    if (storage) Res.string.linked_vault_first_sync_storage_hint else Res.string.linked_vault_first_sync_no_storage_hint

// An open connection alone does not establish that the remote device recognizes us.
internal fun NativeAccountToken.awaitingFirstContact(peers: Map<Id, NativePeerPresence>): Boolean =
    installedBeforePeer && peers.values.none { it.lastMet != null }

// Local advice only. Each pairing checks again under the lock before it sends.
// Warn with one fifth of either allowance left. Round the threshold up to a whole object or byte.
private const val PAIRING_RESERVE_DIVISOR = 5
private const val WARN_COUNT = PAIRING_STATEMENTS_COUNT_LIMIT - PAIRING_STATEMENTS_COUNT_LIMIT / PAIRING_RESERVE_DIVISOR
private const val WARN_BYTES = PAIRING_STATEMENTS_LIMIT - PAIRING_STATEMENTS_LIMIT / PAIRING_RESERVE_DIVISOR

internal suspend fun RememberStateFlowScope.nativePairingWarnings(
    storage: NativeStorage,
    helpsRecover: Boolean,
): List<VaultViewItem.Label> {
    suspend fun warning(
        id: String,
        size: PairingSize,
        near: StringResource,
        over: StringResource,
    ): VaultViewItem.Label? {
        if (size.count < WARN_COUNT && size.bytes < WARN_BYTES) return null
        return VaultViewItem.Label(
            id = id,
            text = AnnotatedString(translate(if (size.fits()) near else over)),
            error = !size.fits(),
        )
    }
    val statements = warning(
        "native_pairing_statements",
        storage.statements,
        near = if (helpsRecover) {
            Res.string.native_pair_shared_history_near_limit_text
        } else {
            Res.string.native_pair_private_history_near_limit_text
        },
        over = if (helpsRecover) {
            Res.string.native_pair_shared_history_over_limit_text
        } else {
            Res.string.native_pair_private_history_over_limit_text
        },
    )
    val boxes = if (helpsRecover && storage.statements.fits()) {
        warning(
            "native_pairing_boxes",
            storage.recoveryBoxes,
            Res.string.native_pair_recovery_data_near_limit_text,
            Res.string.native_pair_recovery_data_over_limit_text,
        )
    } else {
        null
    }
    return listOfNotNull(statements, boxes)
}

/** The names as they are now. */
internal typealias NativeNamesNow = suspend () -> NativeNames

/** The names of the people of [actions]' account and of its [collections], read when a dialog shows. */
internal fun nativeNamesNow(
    actions: NativeAccountActions,
    collections: Flow<List<DCollection>>,
): NativeNamesNow = { NativeNames(actions.people.people(actions.accountId).first(), collections.first()) }

/** The protocol id a `collection` row's id, [rowId], stands for; null for a kept copy's row. */
internal fun nativeCollectionId(rowId: String): Id? = runCatching { Id.parseHex(rowId) }.getOrNull()

/** The names the dialogs show: of the people, and of the collections, by id. */
internal class NativeNames(
    val people: List<NativePerson>,
    private val rows: List<DCollection>,
) {
    private val collections = rows.associate { it.id to it.name }

    /** A private vault's one collection, which no dialog names. */
    private val hidden = rows.filter { it.hidden }.mapTo(HashSet()) { it.id }

    fun collection(id: Id): String = collections[id.toString()] ?: shortId(id)

    /** These names, with the [name] a preview read of the [person]: a review calls them the same all over. */
    fun with(
        person: Id,
        name: String?,
    ) = NativeNames(
        people = people.map { if (it.id == person) it.copy(name = name) else it },
        rows = rows,
    )

    /** Whether a dialog names the collection [id]: not where it is hidden. */
    fun shows(id: Id): Boolean = id.toString() !in hidden
}

/** The first characters of an id: enough to tell devices apart on a screen. */
internal fun shortId(id: Id): String = id.toString().take(SHORT_ID_LENGTH)

internal const val SHORT_ID_LENGTH = 8

/** What a screen calls the device [id]: the [label] its `deviceAdd` carries, else "Device" and its [shortId]. */
internal suspend fun RememberStateFlowScope.nativeDeviceName(
    label: String?,
    id: Id,
): String = label ?: translate(Res.string.native_device_label, shortId(id))

/**
 * What a dialog calls the device [id]: as [nativeDeviceName], with its [shortId] after a label too.
 * Two devices of a person can carry one label, and a removal must name the one it removes.
 */
internal suspend fun RememberStateFlowScope.nativeDeviceDialogName(
    label: String?,
    id: Id,
): String = if (label != null) {
    translate(Res.string.native_device_named, label, shortId(id))
} else {
    nativeDeviceName(null, id)
}

/**
 * The platform a screen shows for [row]'s device: the one its `deviceAdd` carries; for this device
 * without one, this platform; else none, which shows as a device of any kind.
 */
internal fun nativeDevicePlatform(row: NativeDeviceRow): String = row.platform
    ?: CurrentPlatform.keyguardPlatformName().takeIf { row.isThis }.orEmpty()

@Suppress("LongParameterList") // What the rows of the account's screen are made of.
private suspend fun RememberStateFlowScope.nativeAccountItems(
    actions: NativeAccountActions,
    token: NativeAccountToken,
    offers: NativeAccountOffers,
    own: NativeOwnDevices?,
    presence: Map<Id, NativePeerPresence>,
    fingerprint: NativeVaultFingerprint?,
): NativeAccountItems {
    val devices = listOfNotNull(own?.let { nativeDevicesItem(actions, it, presence) })
    val kept = offers.kept.flatMapIndexedTo(mutableListOf<VaultViewItem>()) { index, copy ->
        val label = copy.name ?: shortId(copy.collection)
        val verify = createElevatedAccessVerify(required = true)
        listOfNotNull(
            VaultViewItem.Section("native_kept.group.${copy.collection}").takeIf { index > 0 },
            VaultViewItem.Action(
                id = "native_kept.${copy.collection}",
                title = label,
                text = translate(Res.string.native_kept_review_action),
                leading = { Icon(Icons.Outlined.KeyguardCollection, null) },
                trailing = { ChevronIcon() },
                onClick = {
                    verify.runVerified {
                        val route = NativeReviewRoute.Copy(actions.accountId, copy.collection)
                        navigate(NavigationIntent.NavigateToRoute(route))
                    }
                },
            ),
            VaultViewItem.Action(
                id = "native_kept.discard.${copy.collection}",
                title = translate(Res.string.native_kept_discard_title),
                danger = true,
                leading = { Icon(Icons.Outlined.RemoveCircleOutline, null) },
                onClick = onClick { discardNativeCopy(actions, copy) },
            ),
        )
    }
    if (kept.isNotEmpty()) {
        kept += VaultViewItem.Label(
            id = AccountItemIds.KEPT_HELP,
            horizontalArrangement = Arrangement.Start,
            text = AnnotatedString(translate(Res.string.native_kept_help)),
        )
    }
    val security = listOfNotNull(
        fingerprint?.let { nativeFingerprintItem(actions, it) },
        nativeKeyProtectionItem(token),
        nativeKitItem(actions, token, offers),
        nativeActivityItem(actions.accountId),
    )
    // This version of the app is too old for the account: said once, and nothing that signs is offered.
    val notice = VaultViewItem.Label(
        id = "native_too_old",
        text = AnnotatedString(translate(Res.string.native_account_too_old)),
        error = true,
    ).takeIf { offers.tooOld }
    return NativeAccountItems(
        devices = devices,
        kept = kept,
        security = security,
        helpRecover = if (offers.helpsRecover) nativeHelpRecover(actions) else null,
        notice = notice,
    )
}

private suspend fun RememberStateFlowScope.nativeActivityItem(accountId: String) = VaultViewItem.Action(
    id = "native_activity",
    title = translate(Res.string.native_activity_title),
    leading = { Icon(Icons.Outlined.History, null) },
    trailing = { ChevronIcon() },
    onClick = { navigate(NavigationIntent.NavigateToRoute(NativeActivityRoute(accountId))) },
)

private fun RememberStateFlowScope.nativeHelpRecover(actions: NativeAccountActions) = FlatItemAction(
    id = "native_help_recover",
    title = Res.string.native_pair_recover_help_title.wrap(),
    icon = Icons.Outlined.Backup,
    onClick = {
        val route = NativeAccountPairRoute(actions.accountId, helpsRecover = true)
        navigate(NavigationIntent.NavigateToRoute(route))
    },
)

/**
 * Show the first groups of digits and open the screen to compare the entire fingerprint.
 */
private suspend fun RememberStateFlowScope.nativeFingerprintItem(
    actions: NativeAccountActions,
    fingerprint: NativeVaultFingerprint,
): VaultViewItem.Action = VaultViewItem.Action(
    id = "native_fingerprint",
    title = translate(Res.string.fingerprint),
    text = translate(
        Res.string.native_fingerprint_short,
        fingerprint.groups.take(NATIVE_FINGERPRINT_SHORT_GROUPS).joinToString(" ", "\u2066", "\u2069"),
    ),
    leading = {
        Icon(Icons.Outlined.Fingerprint, null)
    },
    trailing = { ChevronIcon() },
    onClick = {
        val route = NativeAccountVerifyRoute(actions.accountId)
        navigate(NavigationIntent.NavigateToRoute(route))
    },
)

/** The groups of digits the fingerprint's row shows. */
private const val NATIVE_FINGERPRINT_SHORT_GROUPS = 3

/** Only public wrapping parameters go into the dialog and its navigation state. */
private suspend fun RememberStateFlowScope.nativeKeyProtectionItem(token: NativeAccountToken): VaultViewItem.Action {
    val seed = token.signingSeed
    val route = NativeKeyProtectionRoute(
        accountId = token.id,
        hardwareBacked = seed.hardwareKey != null,
        memoryKib = seed.memoryKib,
        passes = seed.passes,
        lanes = seed.lanes,
    )
    return VaultViewItem.Action(
        id = "native_key_protection",
        title = translate(Res.string.native_key_protection_title),
        text = when {
            token.pendingRewrap != null -> translate(Res.string.native_password_finishing)
            token.repair.isNotEmpty() -> translate(Res.string.native_password_repair)
            token.approvalId != null -> translate(Res.string.native_approve_methods)
            else -> translate(Res.string.masterkdf_argon2id)
        },
        leading = { Icon(Icons.Outlined.Shield, null) },
        trailing = { ChevronIcon() },
        onClick = { navigate(NavigationIntent.NavigateToRoute(route)) },
    )
}

/**
 * For a shareable account, offer the pending recovery code or show when the user saved it. Hide the
 * row when neither is available and for private accounts.
 */
private suspend fun RememberStateFlowScope.nativeKitItem(
    actions: NativeAccountActions,
    token: NativeAccountToken,
    offers: NativeAccountOffers,
): VaultViewItem.Action? {
    val savedAt = token.kitSavedAt
    return when {
        token.type != NativeAccountToken.Type.Shareable -> null

        offers.showsKit -> VaultViewItem.Action(
            id = "native_kit",
            title = translate(Res.string.native_recovery_code_title),
            badge = VaultViewItem.Action.Badge(
                text = translate(Res.string.native_recovery_code_not_saved),
                score = NATIVE_KIT_NOT_SAVED_SCORE,
            ),
            leading = { Icon(Icons.Outlined.Key, null) },
            trailing = { ChevronIcon() },
            onClick = onClick { showNativeKit(actions) },
        )

        savedAt != null -> VaultViewItem.Action(
            id = "native_kit",
            title = translate(Res.string.native_recovery_code_title),
            text = translate(Res.string.native_recovery_code_saved_on, actions.formatDay(savedAt)),
            leading = { Icon(Icons.Outlined.Key, null) },
        )

        else -> null
    }
}

/**
 * The row of what the account takes on this device, which opens storage management: the total, how
 * many files it holds and how many are only on other devices, each where there are any, and its
 * parts in a small bar.
 */
private suspend fun RememberStateFlowScope.nativeStorageItem(
    actions: NativeAccountActions,
    storage: NativeStorage,
): VaultViewItem.Action {
    val state = nativeStorageState(storage)
    val files = storage.fileCount.takeIf { it > 0 }
        ?.let { translate(Res.plurals.storage_files_plural, it, it) }
    val elsewhere = storage.elsewhere.takeIf { it > 0 }?.let { count ->
        // After the files, "only on other devices" says of what.
        val res = if (files != null) {
            Res.plurals.native_storage_elsewhere_short_plural
        } else {
            Res.plurals.native_storage_elsewhere_plural
        }
        translate(res, count, count)
    }
    val text = if (files != null && elsewhere != null) {
        translate(Res.string.generic_detail_pair, files, elsewhere)
    } else {
        files ?: elsewhere
    }
    return VaultViewItem.Action(
        id = AccountItemIds.NATIVE_STORAGE,
        title = translate(Res.string.native_storage_on_device, state.total),
        text = text,
        leading = { Icon(Icons.Outlined.Storage, null) },
        trailing = {
            NativeStorageBar(
                segments = state.segments,
                compact = true,
            )
            Spacer(Modifier.width(8.dp))
            ChevronIcon()
        },
        onClick = {
            val route = NativeStorageRoute(actions.accountId)
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )
}

/** The badge's color of a kit not saved yet: a warning, as a certificate that expires soon. */
private const val NATIVE_KIT_NOT_SAVED_SCORE = 0.5f

/**
 * The one row of the devices of this device's person, which opens their screen: how many are
 * active, their names, and how many are connected now; where this device was removed, that.
 * The avatars' status dot is hidden from screen readers, so the text says it too.
 */
private suspend fun RememberStateFlowScope.nativeDevicesItem(
    actions: NativeAccountActions,
    own: NativeOwnDevices,
    presence: Map<Id, NativePeerPresence>,
): VaultViewItem.Action {
    val active = own.active
    val platforms = active.map(::nativeDevicePlatform)
    val connected = own.others.count { presence[it.device]?.connected == true }
    val summary = if (own.stopped) {
        translate(Res.string.native_device_this_removed_text)
    } else {
        nativeNamesText(active.map { nativeDeviceName(it.label, it.device) })
    }
    val connectedText = if (connected > 0) {
        translate(Res.plurals.native_devices_connected_now_plural, connected, connected)
    } else {
        null
    }
    val text = listOfNotNull(summary, connectedText).joinToString(separator = "\n").ifEmpty { null }
    return VaultViewItem.Action(
        id = AccountItemIds.NATIVE_DEVICES,
        title = translate(Res.plurals.native_devices_count_plural, active.size, active.size),
        text = text,
        leading = {
            if (platforms.isNotEmpty()) {
                KeyguardDevicesStack(
                    platforms = platforms,
                    connected = connected > 0,
                )
            } else {
                Icon(Icons.Outlined.Devices, null)
            }
        },
        trailing = { ChevronIcon() },
        onClick = {
            val route = NativeAccountDevicesRoute(actions.accountId)
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )
}

/**
 * The [names] of a row's devices or people, joined; past [NAMES_MAX] the first ones and how many
 * more, as the stack of their avatars shows them.
 */
internal suspend fun RememberStateFlowScope.nativeNamesText(names: List<String>): String? {
    if (names.size <= 1) return names.singleOrNull()?.takeIf { it.isNotEmpty() }
    val separator = translate(Res.string.generic_list_separator)
    return if (names.size <= NAMES_MAX) {
        names.joinToString(separator)
    } else {
        val shown = names.take(NAMES_MAX - 1)
        val more = names.size - shown.size
        translate(Res.plurals.native_names_more_plural, more, shown.joinToString(separator), more)
    }
}

private const val NAMES_MAX = 3

/** What a device's menu calls the action. */
internal val NativeOwnDeviceAction.title: StringResource
    get() = when (this) {
        NativeOwnDeviceAction.Replaced -> Res.string.native_device_remove_replaced

        NativeOwnDeviceAction.Lost,
        NativeOwnDeviceAction.LostAndCut,
        -> Res.string.native_device_report_lost

        NativeOwnDeviceAction.Cut -> Res.string.native_device_cut_off

        NativeOwnDeviceAction.Sync -> Res.string.syncstatus_sync_now
    }

/**
 * Syncs a pending cut, or removes [row] as [action] says: a person's own device replaced or lost after the
 * app password; lost in an account the person hosts, or cut off, after the removal's preview.
 */
internal suspend fun RememberStateFlowScope.runNativeDeviceAction(
    changes: NativeAccountChanges,
    row: NativeDeviceRow,
    action: NativeOwnDeviceAction,
) = when (action) {
    NativeOwnDeviceAction.Replaced -> removeNativeDevice(changes.actions, row, lost = false)
    NativeOwnDeviceAction.Lost -> removeNativeDevice(changes.actions, row, lost = true)
    NativeOwnDeviceAction.LostAndCut -> confirmNativeRemoval(changes, NativeRemoval.Lost(row.device))
    NativeOwnDeviceAction.Cut -> confirmNativeRemoval(changes, NativeRemoval.Cut(row.device))
    NativeOwnDeviceAction.Sync -> changes.sync(row.device)
}

/**
 * Requests approval, and removes [row]'s device, another of the person's own, as [lost] or
 * replaced. The dialog names the device, as no dialog before it does.
 */
private suspend fun RememberStateFlowScope.removeNativeDevice(
    actions: NativeAccountActions,
    row: NativeDeviceRow,
    lost: Boolean,
) {
    val title = if (lost) Res.string.native_device_lost_title else Res.string.native_device_remove_title
    val result = reviewNativeRemoval(
        actions = actions,
        action = NativeSigningAction.Device(row.device, lost),
        vector = Icons.Outlined.Devices,
        title = translate(title),
        message = translate(
            if (lost) Res.string.native_device_report_lost_text else Res.string.native_device_remove_text,
            nativeDeviceDialogName(row.label, row.device),
        ),
    ) { actions.host.removeDevice(actions.accountId, row.device, lost, it) } ?: return
    showAnswer(result)
}

/**
 * This device removes itself from the account: one dialog that says what that
 * means, then a separate approval. Nothing else tells the other devices.
 */
internal suspend fun RememberStateFlowScope.removeThisNativeDevice(
    actions: NativeAccountActions,
    device: Id,
) {
    val result = reviewNativeRemoval(
        actions = actions,
        action = NativeSigningAction.Device(device, false),
        vector = Icons.Outlined.Devices,
        title = translate(Res.string.native_device_remove_self_title),
        message = translate(Res.string.native_device_remove_self_text),
    ) { actions.host.removeDevice(actions.accountId, device, lost = false, it) } ?: return
    showAnswer(result)
}

/**
 * Shows the preview of [removal] the command's own function gives, as sentences, then asks for
 * approval. Confirming runs the command with the preview's mark ([reviewNativeChange]). It waits
 * for a sync first: what the removed one wrote counts only as far as this device holds it.
 */
internal suspend fun RememberStateFlowScope.confirmNativeRemoval(
    changes: NativeAccountChanges,
    removal: NativeRemoval,
) {
    if (!syncBefore(changes, of = removal.of)) return
    val actions = changes.actions
    reviewNativeChange(actions, Icons.Outlined.RemoveCircleOutline) {
        val preview = nativeRemovalPreview(actions, removal) ?: return@reviewNativeChange null
        val now = changes.names()
        NativeChangeReview(
            title = nativeRemovalTitle(removal, now),
            sentences = buildList {
                if (removal is NativeRemoval.Cut) add(translate(Res.string.native_device_cut_text))
                addAll(nativeRemovalTexts(preview, now, actions.formatDate))
            },
            action = when (removal) {
                is NativeRemoval.RemovePerson -> NativeSigningAction.Removal(
                    RemovalTarget.PersonRemove(removal.person),
                    preview.mark,
                )

                is NativeRemoval.Cut -> NativeSigningAction.Removal(
                    RemovalTarget.DeviceCut(removal.device),
                    preview.mark,
                )

                is NativeRemoval.Lost -> NativeSigningAction.Lost(removal.device, preview.mark)
            },
        ) { nativeRemovalCommand(actions, removal, preview.mark, it) }
    }
}

/**
 * The title of [removal]'s dialog, with the [names] as they are now: a person's removal names the
 * person, as no dialog before it does. A cut device is named in the preview's sentences.
 */
private suspend fun RememberStateFlowScope.nativeRemovalTitle(
    removal: NativeRemoval,
    names: NativeNames,
): String = when (removal) {
    is NativeRemoval.RemovePerson ->
        translate(Res.string.native_person_remove_named_title, nativePersonTitleName(names.people, removal.person))

    is NativeRemoval.Cut -> translate(Res.string.native_device_cut_title)

    is NativeRemoval.Lost -> translate(Res.string.native_device_lost_title)
}

/** The preview of [removal], or null, its refusal shown, where none would be signed. */
private suspend fun RememberStateFlowScope.nativeRemovalPreview(
    actions: NativeAccountActions,
    removal: NativeRemoval,
): NativeRemovalPreview? {
    val host = actions.host
    val accountId = actions.accountId
    val io = when (removal) {
        is NativeRemoval.RemovePerson -> host.previewRemoval(accountId, RemovalTarget.PersonRemove(removal.person))
        is NativeRemoval.Cut -> host.previewRemoval(accountId, RemovalTarget.DeviceCut(removal.device))
        is NativeRemoval.Lost -> host.previewLost(accountId, removal.device)
    }
    return io.attempt().bind().fold(
        ifLeft = {
            message(it)
            null
        },
        ifRight = { answer ->
            val refusal = when (answer) {
                is NativeRemovalPreviewAnswer.Ready -> return@fold answer.preview
                NativeRemovalPreviewAnswer.NoAccount -> Res.string.error_native_refused_no_account
                is NativeRemovalPreviewAnswer.Refused -> nativeRefusalMessage(answer.reason)
                NativeRemovalPreviewAnswer.AlreadyCut -> Res.string.native_device_already_cut
                NativeRemovalPreviewAnswer.CutsItself -> Res.string.error_native_host_cuts_itself
            }
            showNativeError(refusal)
            null
        },
    )
}

private fun nativeRemovalCommand(
    actions: NativeAccountActions,
    removal: NativeRemoval,
    mark: NativeRemovalMark,
    approval: NativeApproval,
): IO<NativeHostAnswer> {
    val host = actions.host
    val accountId = actions.accountId
    return when (removal) {
        is NativeRemoval.RemovePerson -> host.remove(
            accountId,
            RemovalTarget.PersonRemove(removal.person),
            mark,
            approval,
        )

        is NativeRemoval.Cut -> host.remove(accountId, RemovalTarget.DeviceCut(removal.device), mark, approval)

        is NativeRemoval.Lost -> host.reportLost(accountId, removal.device, mark, approval)
    }
}

/**
 * What the removal of [preview] takes away, a sentence each, with the people's and collections'
 * [names]. The dialog's title names the collection [titled] already: no sentence does it again.
 */
internal suspend fun RememberStateFlowScope.nativeRemovalTexts(
    preview: NativeRemovalPreview,
    names: NativeNames,
    formatDate: (Instant) -> String,
    titled: Id? = null,
): List<String> = nativeRemovalSentences(preview, names.people)
    .mapNotNull { shownSentence(it, names) }
    .map { titledSentence(it, names, titled) ?: translateSentence(it, names, formatDate) }

/** A [sentence] about the collection [titled] alone, which it does not name; null for any other. */
private suspend fun RememberStateFlowScope.titledSentence(
    sentence: NativeRemovalSentence,
    names: NativeNames,
    titled: Id?,
): String? = when {
    titled == null -> null

    sentence is NativeRemovalSentence.MayKeep && sentence.collections == listOf(titled) ->
        translate(Res.string.native_removal_may_keep_titled)

    sentence is NativeRemovalSentence.ReadersAfter && sentence.collection == titled -> {
        val people = sentence.people.map { nativePersonDialogName(names.people, it) }
        translate(
            Res.string.native_removal_readers_after_titled,
            people.joinToString(translate(Res.string.generic_list_separator)),
        )
    }

    else -> null
}

/**
 * [sentence] without the collections no dialog names, a private vault's hidden one; null where
 * it is about those only. That the removed side may keep a copy is said of the vault then: it is
 * what a lost device of a private vault keeps.
 */
private fun shownSentence(
    sentence: NativeRemovalSentence,
    names: NativeNames,
): NativeRemovalSentence? = when (sentence) {
    is NativeRemovalSentence.MayKeep ->
        sentence.collections
            .filter(names::shows)
            .takeIf { it.isNotEmpty() }
            ?.let(NativeRemovalSentence::MayKeep)
            ?: NativeRemovalSentence.MayKeepVault

    is NativeRemovalSentence.ReadersAfter -> sentence.takeIf { names.shows(it.collection) }

    else -> sentence
}

/** A sentence of a removal's preview, with the people's and collections' [names]. */
private suspend fun RememberStateFlowScope.translateSentence(
    sentence: NativeRemovalSentence,
    names: NativeNames,
    formatDate: (Instant) -> String,
): String {
    suspend fun person(id: Id) = nativePersonDialogName(names.people, id)
    suspend fun device(
        person: Id,
        device: Id,
    ): String {
        val label = names.people.firstNotNullOfOrNull { p -> p.devices.firstOrNull { it.id == device } }?.label
        return translate(Res.string.native_device_of_person, person(person), nativeDeviceDialogName(label, device))
    }
    return when (sentence) {
        is NativeRemovalSentence.Newest -> translate(
            Res.string.native_removal_newest,
            device(sentence.person, sentence.device),
            formatDate(sentence.arrivedAt),
        )

        is NativeRemovalSentence.NoneHeld ->
            translate(Res.string.native_removal_none_held, device(sentence.person, sentence.device))

        is NativeRemovalSentence.NotReceived ->
            translate(Res.plurals.native_removal_not_received_plural, sentence.count, sentence.count)

        is NativeRemovalSentence.MayKeep -> translate(
            Res.string.native_removal_may_keep,
            sentence.collections.joinToString(translate(Res.string.generic_list_separator)) { names.collection(it) },
        )

        NativeRemovalSentence.MayKeepVault -> translate(Res.string.native_removal_may_keep_vault)

        is NativeRemovalSentence.ReadersAfter -> translate(
            Res.string.native_removal_readers_after,
            names.collection(sentence.collection),
            sentence.people.map { person(it) }.joinToString(translate(Res.string.generic_list_separator)),
        )

        NativeRemovalSentence.Rekeys -> translate(Res.string.native_removal_rekeys)

        NativeRemovalSentence.LeftOutChanges -> translate(Res.string.native_removal_left_out_changes)

        NativeRemovalSentence.LeftOutKeys -> translate(Res.string.native_removal_left_out_keys)

        NativeRemovalSentence.EnrolsAnother -> translate(Res.string.native_removal_enrols_another)
    }
}

/** Asks whether to discard the kept copy [copy] of this device, and discards it: no password. */
internal suspend fun RememberStateFlowScope.discardNativeCopy(
    actions: NativeAccountActions,
    copy: NativeKeptCollection,
) {
    val discard = actions.discard ?: return
    val confirmed = awaitConfirmation(
        confirmationRouteFactory = actions.confirmationRouteFactory,
        args = ConfirmationRoute.Args(
            icon = icon(Icons.Outlined.KeyguardCollection),
            title = translate(Res.string.native_kept_discard_title),
            message = translate(Res.string.native_kept_discard_text, copy.name ?: shortId(copy.collection)),
        ),
    ) is ConfirmationResult.Confirm
    if (confirmed) {
        discard(actions.accountId, copy.collection).attempt().bind().fold(
            ifLeft = { message(it) },
            ifRight = {},
        )
    }
}

/**
 * Asks for the app password, and shows the waiting code of the recovery kit with its two ways
 * out; either, once confirmed, ends the waiting, and a saved code is kept as when. The code's
 * characters are wiped once the dialog that shows them goes.
 */
@Suppress("ReturnCount") // No kit, no password, or a code that is not shown.
internal suspend fun RememberStateFlowScope.showNativeKit(
    actions: NativeAccountActions,
) {
    val kit = actions.kit ?: return
    val password = awaitNativePassword(
        actions = actions,
        vector = Icons.Outlined.Key,
        title = translate(Res.string.native_recovery_code_title),
    ) ?: return
    val paper = when (val answer = kit.show(actions.accountId, password)) {
        is NativeKitShowAnswer.Shown -> answer.paper
        NativeKitShowAnswer.NeedsRepair -> return showNativeError(Res.string.native_password_repair)
        NativeKitShowAnswer.Pending -> return showNativeError(Res.string.native_password_finishing)
        NativeKitShowAnswer.WrongPassword -> return showNativeError(Res.string.error_incorrect_password)
        NativeKitShowAnswer.NoneWaits -> return showNativeError(Res.string.error_native_recovery_code_unavailable)
        NativeKitShowAnswer.NoAccount -> return showNativeError(Res.string.error_native_refused_no_account)
    }
    val result = try {
        awaitNativeKitCode(paper)
    } finally {
        paper.fill('\u0000')
    }
    val done = when (result) {
        NativeKitCodeResult.Saved -> true

        NativeKitCodeResult.Discard -> awaitConfirmation(
            confirmationRouteFactory = actions.confirmationRouteFactory,
            args = ConfirmationRoute.Args(
                icon = icon(Icons.Outlined.Key),
                title = translate(Res.string.native_recovery_code_discard_title),
                message = translate(Res.string.native_recovery_code_discard_text),
            ),
        ) is ConfirmationResult.Confirm

        NativeKitCodeResult.Closed -> false
    }
    if (done) kit.done(actions.accountId, saved = result == NativeKitCodeResult.Saved)
}

private suspend fun RememberStateFlowScope.awaitNativeKitCode(paper: CharArray): NativeKitCodeResult {
    val deferred = CompletableDeferred<NativeKitCodeResult>()
    val route = registerRouteResultReceiver(NativeKitCodeRoute(paper)) { result ->
        deferred.complete(result)
    }
    navigate(NavigationIntent.NavigateToRoute(route))
    return deferred.await()
}

/** Keep the review separate from verification. Cancelling the prompt returns to the review. */
internal suspend fun RememberStateFlowScope.reviewNativeRemoval(
    actions: NativeAccountActions,
    action: NativeSigningAction,
    vector: ImageVector,
    title: String,
    message: String? = null,
    run: (NativeApproval) -> IO<NativeHostAnswer>,
): Either<Throwable, NativeHostAnswer>? {
    val review = nativeActionDialog(
        action = action,
        args = ConfirmationRoute.Args(
            icon = icon(vector),
            title = title,
            message = message,
            confirmLabel = translate(Res.string.continue_),
        ),
    )
    while (true) {
        ensureScreenOpen()
        val answer = awaitConfirmation(actions.confirmationRouteFactory, review)
        if (answer !is ConfirmationResult.Confirm) return null
        val result = runNativeChange(
            actions.accountId,
            actions.host.approvals,
            actions.confirmationRouteFactory,
            title,
            action,
            icon(vector),
            run = run,
        )
        if (result != null) return result
    }
}

private suspend fun RememberStateFlowScope.awaitNativePassword(
    actions: NativeAccountActions,
    vector: ImageVector,
    title: String,
    message: String? = null,
): String? = awaitConfirmationDialog(
    confirmationRouteFactory = actions.confirmationRouteFactory,
    item = nativeHostPasswordItem(),
    icon = icon(vector),
    title = title,
    message = message,
)

internal suspend fun RememberStateFlowScope.showNativeError(res: StringResource) {
    message(ToastMessage(type = ToastMessage.Type.ERROR, title = translate(res)))
}
