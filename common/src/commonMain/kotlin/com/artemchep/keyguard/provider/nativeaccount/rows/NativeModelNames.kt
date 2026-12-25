package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames

/**
 * Where each member of the app's model goes that is no name of format 1.
 * The format's own names are data, [FormatNames.V1], and nothing here reads a serializer:
 * `NativeModelNamesTest` checks that every member of [BitwardenCipher] and [BitwardenFolder] is
 * a part, a member of the person's view, a local member or a worked-out one, so that a member
 * added to the model later is not forgotten.
 */
object NativeModelNames {
    /**
     * The members of [BitwardenCipher] that are local to a device, by pointer: none of
     * them is synced.
     */
    val cipherLocal: Set<String> = setOf(
        "/accountId",
        "/cipherId",
        "/service",
        "/remoteEntity",
        "/organizationId",
        "/collectionIds",
        "/revisionDate",
        "/keyBase64",
        "/sourceData",
    )

    /** The members of [BitwardenCipher] that are the person's own: written to their view of the item. */
    val cipherView: Set<String> = setOf(
        "/folderId",
        "/favorite",
        "/ignoredAlerts",
    )

    /**
     * What a device works out from the rest, by pointer: never synced,
     * kept from the row before only where what it was worked out from is the same.
     */
    val cipherWorkedOut: Set<String> = setOf(
        "/login/passwordStrength",
        "/gpgKey/metadata",
    )

    /**
     * `/login/passwordHistory`, which the model keeps only to read old records: no part.
     * A native row never has it.
     */
    val cipherLegacy: Set<String> = setOf(
        "/login/passwordHistory",
    )

    /** The members of [BitwardenFolder] that are local to a device. */
    val folderLocal: Set<String> = setOf(
        "/accountId",
        "/folderId",
        "/service",
        "/revisionDate",
    )
}
