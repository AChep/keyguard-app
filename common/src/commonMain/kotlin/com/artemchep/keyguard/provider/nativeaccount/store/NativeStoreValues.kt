package com.artemchep.keyguard.provider.nativeaccount.store

import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import kotlinx.serialization.Serializable
import kotlin.time.Instant

// The values the protocol's tables keep beside the bytes.

/** `nativeStatement.state`. */
internal object NativeStatementState {
    /** Taken and kept. */
    const val HELD = "held"

    /** A void `deviceAdd` kept beside a header of its device. */
    const val BESIDE = "beside"

    /** Found void and not kept: the id alone. */
    const val VOID = "void"
}

/** `nativePayload.state`. */
internal object NativePayloadState {
    const val HELD = "held"
    const val ERASED = "erased"

    /**
     * Its bytes match its header, and it does not open or does not carry exactly the paths
     * the header sets: kept as received, and for every rule not there.
     */
    const val UNREADABLE = "unreadable"
}

/** `nativeAsk.kind`. */
internal object NativeAskKind {
    /** An id an item's headers name in `replaces` and the device does not read. */
    const val HEADER = "header"

    /** An entry that wins a field the device reads, whose payload it does not hold. */
    const val PAYLOAD = "payload"
}

/** `nativeCleanup.kind`. */
object NativeCleanupKind {
    /** A file the app wrote, by its uri. */
    const val FILE = "file"

    /** A key the platform keeps, by what the token stores of it. */
    const val PLATFORM_KEY = "platformKey"

    /** The account's directory of blob files, by the account's local id. */
    const val BLOB_DIRECTORY = "blobDirectory"

    /** The account's directory of files that are being sealed, by the account's local id. */
    const val SEALING_DIRECTORY = "sealingDirectory"

    /**
     * A blob file that discarding a kept copy freed, by its blob's id in
     * hexadecimal, of the account `nativeCleanup.accountId` names: deleted once nothing has it
     * open, unless its blob has a row again by then.
     */
    const val BLOB = "blob"
}

/** `nativeBlob.state`. */
internal object NativeBlobState {
    /** Its file is on the device. */
    const val HELD = "held"

    /** A payload the device holds lists it, and its file is not here yet: the device fetches it. */
    const val WANTED = "wanted"
}

/** `nativeBlob.keptBy`. */
internal object NativeBlobKeptBy {
    /**
     * An automatic download. Held files stay while listed, even if the limit is lowered.
     * Earlier versions also recorded small local originals this way.
     */
    const val RULE = "rule"

    /** A file this device sealed: it stays here while a payload the device holds lists it. */
    const val PINNED = "pinned"

    /** A cached file. Independent offline pins protect it from expiry. */
    const val DEMAND = "demand"
}

/**
 * The opened `what` of a header beside its item and time: the lists in the order they were
 * written, so that a payload's paths can be checked against them again.
 * Paths and ids are no secret.
 */
@Serializable
internal class StoredWhat(
    val set: List<String>,
    val del: List<String>,
    val replaces: List<String>,
)

/** A recorded check: 1 valid, 0 not, null not checked yet. */
internal fun Boolean?.toCheck(): Long? = this?.let { if (it) 1L else 0L }

internal fun Boolean.toFlag(): Long = if (this) 1L else 0L

internal fun Instant.toColumn(): Long = toEpochMilliseconds()

/** The name of a statement's kind, as the format names it. */
@Suppress("CyclomaticComplexMethod") // One branch for each kind of format 1.
internal fun Statement.kindName(): String = when (this) {
    is Genesis -> "genesis"
    is Settings -> "settings"
    is PersonAdd -> "personAdd"
    is PersonRemove -> "personRemove"
    is Rename -> "rename"
    is Create -> "create"
    is Grant -> "grant"
    is Revoke -> "revoke"
    is Rekey -> "rekey"
    is Purge -> "purge"
    is CollectionDelete -> "collectionDelete"
    is DeviceAdd -> "deviceAdd"
    is DeviceRemove -> "deviceRemove"
    is DeviceCut -> "deviceCut"
    is CutPage -> "cutPage"
}
