package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder

/** A row as the native account's store wrote it, with the revision it drew. */
class NativeWrittenRow<T>(
    val row: T,
    val revision: Long,
) {
    override fun toString(): String = "NativeWrittenRow(revision=$revision)"
}

/**
 * The rows written in one transaction, each as last written, and the ids of those taken away:
 * what a save gives back.
 */
class NativeRowsWritten {
    val ciphers = linkedMapOf<String, NativeWrittenRow<BitwardenCipher>>()
    val folders = linkedMapOf<String, NativeWrittenRow<BitwardenFolder>>()
    val collections = linkedMapOf<String, NativeWrittenRow<BitwardenCollection>>()
    val ciphersGone = linkedSetOf<String>()
    val foldersGone = linkedSetOf<String>()

    internal fun recordCipher(
        row: BitwardenCipher,
        revision: Long,
    ) {
        ciphers[row.cipherId] = NativeWrittenRow(row, revision)
        ciphersGone -= row.cipherId
    }

    internal fun recordCipherGone(cipherId: String) {
        ciphers -= cipherId
        ciphersGone += cipherId
    }

    internal fun recordFolder(
        row: BitwardenFolder,
        revision: Long,
    ) {
        folders[row.folderId] = NativeWrittenRow(row, revision)
        foldersGone -= row.folderId
    }

    internal fun recordFolderGone(folderId: String) {
        folders -= folderId
        foldersGone += folderId
    }

    override fun toString(): String = "NativeRowsWritten(" +
        "ciphers=${ciphers.size}, folders=${folders.size}, collections=${collections.size}, " +
        "ciphersGone=${ciphersGone.size}, foldersGone=${foldersGone.size})"
}
