package com.artemchep.keyguard.common.service.keepass

import app.keemobile.kotpass.database.Credentials
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddKeePassAccountParams
import com.artemchep.keyguard.test.withTempDirectory
import kotlin.io.path.writeBytes
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class KeePassDatabaseKeyFileOnlyTest {
    private val fileService = FileServiceImpl()
    private val base64Service = Base64ServiceJvm()

    @Test
    fun `key file only db opens without a password`() = runTest {
        withTempDirectory("keyguard-keepass-test") { dir ->
            val keyBytes = "key-file".encodeToByteArray()
            val dbUri = dir.resolve("vault.kdbx").apply {
                writeBytes(encodeCheapKeePassDatabase(Credentials.from(keyBytes)))
            }.toUri().toString()
            val keyUri = dir.resolve("vault.key").apply {
                writeBytes(keyBytes)
            }.toUri().toString()

            val prepared = prepareKeePassDatabase(
                fileService = fileService,
                params = params(
                    mode = AddKeePassAccountParams.Mode.Open,
                    dbUri = dbUri,
                    keyUri = keyUri,
                    password = "",
                ),
            )
            val keyData = assertNotNull(prepared.keyData)

            // Re-open through the persisted token, the way
            // the app does it after the account is added.
            val database = openKeePassDatabase(
                token = KeePassToken(
                    id = "account-id",
                    key = KeePassToken.Key(
                        passwordBase64 = "",
                        keyBase64 = base64Service.encodeToString(keyData),
                    ),
                    files = KeePassToken.Files(
                        databaseUri = dbUri,
                        databaseFileName = "vault.kdbx",
                    ),
                ),
                fileService = fileService,
                base64Service = base64Service,
            )
            assertNotNull(database)

            // An empty password must be treated as "no password",
            // not as a password of zero length.
            assertFails {
                openKeePassDatabase(
                    token = KeePassToken(
                        id = "account-id",
                        key = KeePassToken.Key(
                            passwordBase64 = base64Service.encodeToString("secret"),
                            keyBase64 = base64Service.encodeToString(keyData),
                        ),
                        files = KeePassToken.Files(
                            databaseUri = dbUri,
                            databaseFileName = "vault.kdbx",
                        ),
                    ),
                    fileService = fileService,
                    base64Service = base64Service,
                )
            }
        }
    }

    @Test
    fun `empty password without key file is rejected`() = runTest {
        withTempDirectory("keyguard-keepass-test") { dir ->
            val dbUri = dir.resolve("vault.kdbx").toUri().toString()
            assertFailsWith<IllegalArgumentException> {
                prepareKeePassDatabase(
                    fileService = fileService,
                    params = params(
                        mode = AddKeePassAccountParams.Mode.New(allowOverwrite = false),
                        dbUri = dbUri,
                        password = "",
                    ),
                )
            }
        }
    }

    private fun params(
        mode: AddKeePassAccountParams.Mode,
        dbUri: String,
        password: String,
        keyUri: String? = null,
    ) = AddKeePassAccountParams(
        mode = mode,
        dbUri = dbUri,
        dbFileName = "vault.kdbx",
        webDav = null,
        keyUri = keyUri,
        password = password,
    )
}
