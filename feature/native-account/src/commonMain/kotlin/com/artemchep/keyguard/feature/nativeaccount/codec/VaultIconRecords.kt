package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** Only the id goes in signed history. Active members exchange the salt and PNG together. */
class VaultIconRecords(private val primitives: Primitives) {
    fun create(png: ByteArray): PublicBytes {
        require(png.size in 1..MAX_PNG)
        return PublicBytes(primitives.crypto.randomBytes(SALT_SIZE) + png)
    }

    fun id(record: PublicBytes): Id = Id.of(primitives.hash(Labels.VAULT_ICON, record.toByteArray()))

    fun open(
        record: PublicBytes,
        expected: Id,
    ): ByteArray? {
        if (record.size !in (SALT_SIZE + 1)..(SALT_SIZE + MAX_PNG) || id(record) != expected) return null
        return record.toByteArray().copyOfRange(SALT_SIZE, record.size)
    }

    private companion object {
        const val MAX_PNG = 2048
    }
}
