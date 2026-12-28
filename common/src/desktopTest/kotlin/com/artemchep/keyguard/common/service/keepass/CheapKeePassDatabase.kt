package com.artemchep.keyguard.common.service.keepass

import app.keemobile.kotpass.cryptography.EncryptedValue
import app.keemobile.kotpass.database.Credentials
import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.encode
import app.keemobile.kotpass.database.header.KdfParameters
import okio.ByteString.Companion.toByteString

/**
 * The database [createKeePassDatabase] makes, with a cheap key derivation
 * instead of Argon2. The parameters are in the file header and a save keeps
 * them, so everything that later opens or saves the file is cheap as well.
 *
 * Tests of a new database, such as `KeePassDatabasePreparationTest`, keep the
 * production parameters.
 */
internal fun createCheapKeePassDatabase(credentials: Credentials): KeePassDatabase.Ver4x {
    val database = createKeePassDatabase(credentials)
    return database.copy(
        header = database.header.copy(
            kdfParameters = KdfParameters.Aes(
                rounds = 1U,
                seed = ByteArray(32) { it.toByte() }.toByteString(),
            ),
        ),
    )
}

/** The file of an empty [createCheapKeePassDatabase]. */
internal fun encodeCheapKeePassDatabase(credentials: Credentials): ByteArray =
    createCheapKeePassDatabase(credentials).encode(cipherProviders = keePassCipherProviders)

/** The file of an empty [createCheapKeePassDatabase] that a [password] opens. */
internal fun encodeCheapKeePassDatabase(password: String): ByteArray =
    encodeCheapKeePassDatabase(Credentials.from(EncryptedValue.fromString(password)))
