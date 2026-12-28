package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalPreview
import com.artemchep.keyguard.provider.nativeaccount.people.NativeDeviceRemoval
import com.artemchep.keyguard.provider.nativeaccount.people.NativeKeptCollection
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativePersonDevice
import com.artemchep.keyguard.provider.nativeaccount.people.NativeThisDevice
import kotlin.time.Instant

/** What a person can do from a device row. */
internal enum class NativeOwnDeviceAction {
    /** A `deviceRemove`: the device was replaced. */
    Replaced,

    /** A `deviceRemove` with `lost`, in an account the person is a guest in. */
    Lost,

    /** In an account the person hosts, "lost" also signs the host's `deviceCut`: it has a preview. */
    LostAndCut,

    /** The host cuts off edits from a device, including one already removed from sync. */
    Cut,

    /** Fetch the rest of a cut already signed by the owner. */
    Sync,
}

/** A pending cut needs the rest of its details from another peer, never another signature. */
internal fun NativePersonDevice.nativeCutActions(isHost: Boolean): List<NativeOwnDeviceAction> = when {
    removal == NativeDeviceRemoval.PendingCut -> listOf(NativeOwnDeviceAction.Sync)
    isHost && canCut -> listOf(NativeOwnDeviceAction.Cut)
    else -> emptyList()
}

/**
 * A device of this device's person, as the devices screen lists it: [isThis] where it is this
 * device, which can remove itself where it [signs]; [actions] for another device, none where
 * this build is below the account's minimum version. Its label and platform come from the registration.
 */
internal data class NativeDeviceRow(
    val device: Id,
    val isThis: Boolean,
    val active: Boolean,
    val actions: List<NativeOwnDeviceAction>,
    val signs: Boolean = true,
    val label: String? = null,
    val platform: String? = null,
    val removal: NativeDeviceRemoval? = null,
)

/**
 * What the account's screen offers of a native account beside its sharing.
 *
 * @property devices the person's own devices, this one marked; only on an active device.
 * @property kept the collections this device keeps a copy of, each to discard.
 * @property showsKit a recovery kit's code waits on this device; never for a private account.
 * @property helpsRecover this device helps someone recover with their kit: an active device of a
 * shareable account, whoever its person is.
 * @property tooOld this build is below the account's minimum version: the
 * screen says so, and offers nothing that signs: no removal, no help to recover. What makes no
 * object stays: the devices listed, a kept copy discarded, a kit's code.
 */
internal data class NativeAccountOffers(
    val devices: List<NativeDeviceRow> = emptyList(),
    val kept: List<NativeKeptCollection> = emptyList(),
    val showsKit: Boolean = false,
    val helpsRecover: Boolean = false,
    val tooOld: Boolean = false,
)

/**
 * The offers of a native account on this device, by its [token], the [people] it knows, [thisDevice],
 * the copies it [kept], and whether a kit's code [kitWaits].
 */
internal fun nativeAccountOffers(
    token: NativeAccountToken?,
    people: List<NativePerson>,
    thisDevice: NativeThisDevice?,
    kept: List<NativeKeptCollection>,
    kitWaits: Boolean,
): NativeAccountOffers {
    if (token == null) return NativeAccountOffers()
    val shareable = token.type == NativeAccountToken.Type.Shareable
    // An active device: it names itself, has not stopped, and its person is active.
    val device = thisDevice?.id?.takeIf { !thisDevice.stopped && token.device == it.toString() }
    val own = people.firstOrNull { it.isOwn && it.active }?.takeIf { device != null }
    val active = own != null
    // Below the account's minimum version nothing that signs is offered.
    val tooOld = thisDevice?.belowMinimum == true
    val devices = if (own != null && device != null) {
        nativeDeviceRows(own, device, shareable, signs = !tooOld)
    } else {
        emptyList()
    }
    return NativeAccountOffers(
        devices = devices,
        kept = kept,
        showsKit = kitWaits && shareable,
        helpsRecover = active && shareable && !tooOld && thisDevice?.pendingCuts != true,
        tooOld = tooOld,
    )
}

private fun nativeDeviceRows(
    own: NativePerson,
    thisDevice: Id,
    shareable: Boolean,
    signs: Boolean,
): List<NativeDeviceRow> {
    val others = when {
        !own.isHost -> listOf(NativeOwnDeviceAction.Replaced, NativeOwnDeviceAction.Lost)

        shareable -> listOf(
            NativeOwnDeviceAction.Replaced,
            NativeOwnDeviceAction.LostAndCut,
            NativeOwnDeviceAction.Cut,
        )

        // A private account's person is its host: "lost" also cuts.
        else -> listOf(NativeOwnDeviceAction.Replaced, NativeOwnDeviceAction.LostAndCut)
    }
    return own.devices.map { device ->
        val isThis = device.id == thisDevice
        NativeDeviceRow(
            device = device.id,
            isThis = isThis,
            active = device.active,
            actions = when {
                isThis || !signs -> emptyList()
                device.active -> others
                else -> device.nativeCutActions(own.isHost)
            },
            signs = signs,
            label = device.label,
            platform = device.platform,
            removal = device.removal,
        )
    }
}

/**
 * The devices of this device's person, as the devices screen and the account's screen list them:
 * [thisDevice], the [others] that are active, and the [removed] ones, each list by label, then by
 * id. A device has the row [NativeAccountOffers.devices] gives it; where that gives none, because
 * this device [stopped], it has a row with nothing to do.
 */
internal data class NativeOwnDevices(
    val thisDevice: NativeDeviceRow,
    val others: List<NativeDeviceRow>,
    val removed: List<NativeDeviceRow>,
    val stopped: Boolean,
    val tooOld: Boolean,
) {
    /** This device signs: it adds the account to another device, and removes itself. */
    val signs: Boolean get() = thisDevice.signs && thisDevice.active

    /** The active devices, this one first. */
    val active: List<NativeDeviceRow> get() = listOfNotNull(thisDevice.takeIf { it.active }) + others
}

internal fun nativeOwnDevices(
    token: NativeAccountToken,
    people: List<NativePerson>,
    thisDevice: NativeThisDevice?,
): NativeOwnDevices? {
    val offers = nativeAccountOffers(token, people, thisDevice, kept = emptyList(), kitWaits = false)
    return nativeOwnDevices(people, thisDevice, offers)
}

/**
 * The devices belonging to the same person as [thisDevice], with the permitted actions for each.
 * Returns null when the local device is unavailable.
 */
internal fun nativeOwnDevices(
    people: List<NativePerson>,
    thisDevice: NativeThisDevice?,
    offers: NativeAccountOffers,
): NativeOwnDevices? {
    if (thisDevice == null) return null
    val offered = offers.devices.associateBy { it.device }
    val rows = people.firstOrNull { it.isOwn }?.devices.orEmpty().map { device ->
        offered[device.id] ?: NativeDeviceRow(
            device = device.id,
            isThis = device.id == thisDevice.id,
            active = device.active,
            actions = emptyList(),
            signs = false,
            label = device.label,
            platform = device.platform,
            removal = device.removal,
        )
    }
    val thisRow = rows.firstOrNull { it.isThis } ?: NativeDeviceRow(
        device = thisDevice.id,
        isThis = true,
        active = !thisDevice.stopped,
        actions = emptyList(),
        signs = false,
    )
    val others = rows.filter { !it.isThis }.sortedWith(nativeDeviceOrder)
    return NativeOwnDevices(
        thisDevice = thisRow,
        others = others.filter { it.active },
        removed = others.filter { !it.active },
        stopped = thisDevice.stopped,
        tooOld = offers.tooOld,
    )
}

/** The order the screens list devices in: named ones first, by name; then the rest, by id. */
internal val nativeDeviceOrder: Comparator<NativeDeviceRow> =
    compareBy<NativeDeviceRow, String?>(nullsLast(String.CASE_INSENSITIVE_ORDER)) { it.label }
        .thenBy { it.device }

/** A removal that has a preview: the host's two, and a lost report in an account the person hosts. */
internal sealed interface NativeRemoval {
    /** The person or the device that is removed. */
    val of: Id

    data class RemovePerson(val person: Id) : NativeRemoval {
        override val of get() = person
    }

    data class Cut(val device: Id) : NativeRemoval {
        override val of get() = device
    }

    data class Lost(val device: Id) : NativeRemoval {
        override val of get() = device
    }
}

/** One sentence of a removal's preview. */
internal sealed interface NativeRemovalSentence {
    /** The newest change this device holds from [device], of [person], arrived [arrivedAt]. */
    data class Newest(
        val device: Id,
        val person: Id,
        val arrivedAt: Instant,
    ) : NativeRemovalSentence

    /** This device holds no change from [device], of [person]. */
    data class NoneHeld(
        val device: Id,
        val person: Id,
    ) : NativeRemovalSentence

    /** [count] changes have values that never arrived. */
    data class NotReceived(val count: Int) : NativeRemovalSentence

    /** The removed side may keep a copy of [collections]. */
    data class MayKeep(val collections: List<Id>) : NativeRemovalSentence

    /** The removed side may keep a copy of the vault: a private vault, whose one collection no dialog names. */
    data object MayKeepVault : NativeRemovalSentence

    /** [collection] is read by [people] afterwards. */
    data class ReadersAfter(
        val collection: Id,
        val people: List<Id>,
    ) : NativeRemovalSentence

    /** `rekey` statements follow. */
    data object Rekeys : NativeRemovalSentence

    /** Part of what the removed side wrote is left out for size, and no longer counts. */
    data object LeftOutChanges : NativeRemovalSentence

    /** New keys or keyboxes are left out for size, to later `rekey` statements. */
    data object LeftOutKeys : NativeRemovalSentence

    /** A guest's device is cut: their person can enrol another; only removing them keeps them out. */
    data object EnrolsAnother : NativeRemovalSentence
}

/**
 * The sentences of [preview], each where its fact holds, by the [people] of the account: the
 * host's devices enrol another too, but that is said only of a guest's.
 */
@Suppress("CyclomaticComplexMethod") // One condition for each sentence.
internal fun nativeRemovalSentences(
    preview: NativeRemovalPreview,
    people: List<NativePerson>,
): List<NativeRemovalSentence> = buildList {
    preview.devices.forEach { device ->
        val arrivedAt = device.arrivedAt
        this += if (device.newest != null && arrivedAt != null) {
            NativeRemovalSentence.Newest(device.device, device.person, arrivedAt)
        } else {
            NativeRemovalSentence.NoneHeld(device.device, device.person)
        }
    }
    if (preview.notReceived.isNotEmpty()) this += NativeRemovalSentence.NotReceived(preview.notReceived.size)
    if (preview.mayKeep.isNotEmpty()) this += NativeRemovalSentence.MayKeep(preview.mayKeep)
    preview.readersAfter.entries
        .sortedBy { it.key }
        .forEach { (collection, readers) -> this += NativeRemovalSentence.ReadersAfter(collection, readers) }
    if (preview.rekeys) this += NativeRemovalSentence.Rekeys
    val leftOut = preview.leftOut
    if (leftOut.cutOffs.ends.isNotEmpty() || leftOut.cutOffs.chains.isNotEmpty() || leftOut.devices.isNotEmpty()) {
        this += NativeRemovalSentence.LeftOutChanges
    }
    if (leftOut.keyboxes.isNotEmpty() || leftOut.declarations.isNotEmpty()) this += NativeRemovalSentence.LeftOutKeys
    val cut = preview.target as? RemovalTarget.DeviceCut
    val cutPerson = cut?.let { target -> preview.devices.firstOrNull { it.device == target.device }?.person }
    val ofGuest = cutPerson != null && people.none { it.id == cutPerson && it.isHost }
    if (preview.enrolsAnother && ofGuest) this += NativeRemovalSentence.EnrolsAnother
}
