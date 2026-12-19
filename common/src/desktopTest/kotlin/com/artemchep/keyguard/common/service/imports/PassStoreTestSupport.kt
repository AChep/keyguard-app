package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpEncryptFileRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpLiteralFileName
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPublicKey
import com.artemchep.keyguard.crypto.NativeGpgOpenPgpService
import com.artemchep.keyguard.util.io.toSource
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

private val passStoreGpg = NativeGpgOpenPgpService()

/**
 * Encrypts an entry of a store for the [publicKeys] with Keyguard's own
 * OpenPGP, as binary, the way pass does.
 */
internal fun encryptPassEntry(
    bytes: ByteArray,
    publicKeys: List<GpgOpenPgpPublicKey>,
): ByteArray {
    val output = Buffer()
    passStoreGpg.encryptFile(
        GpgOpenPgpEncryptFileRequest(
            input = bytes.toSource(),
            output = output,
            publicKeys = publicKeys,
            candidateRevocationKeys = emptyList(),
            fileName = GpgOpenPgpLiteralFileName.fromUntrusted(""),
            armored = false,
        ),
    )
    return output.readByteArray()
}

/** Zips the files of a store as a user would. */
internal fun zipPassStore(
    vararg entries: Pair<String, ByteArray>,
): ByteArray {
    val output = ByteArrayOutputStream()
    ZipOutputStream(output).use { zip ->
        entries.forEach { (name, bytes) ->
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return output.toByteArray()
}
