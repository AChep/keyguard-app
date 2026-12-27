package com.artemchep.keyguard.core.store.bitwarden

import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.model.toFileLocation
import com.artemchep.keyguard.common.model.toGoogleDriveLocation
import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class FileLocationGoogleDriveSerializationTest {
    private val json = createApplicationJson()

    private val refreshTokenAccount = OAuthAccount(
        providerAccountId = "permission-id",
        email = "user@example.com",
        displayName = "User",
        grant = OAuthGrant.RefreshToken(
            clientId = "client-id.apps.googleusercontent.com",
            refreshToken = Password("1//secret-refresh-token"),
        ),
        scopes = setOf("https://www.googleapis.com/auth/drive.file"),
    )

    private val playServicesAccount = refreshTokenAccount.copy(
        grant = OAuthGrant.GooglePlayServices,
    )

    @Test
    fun `a Google Drive location with a refresh token round-trips`() {
        val location = FileLocation.GoogleDrive(
            account = refreshTokenAccount,
            fileId = "file-id",
            parentId = "folder-id",
            pathHint = "Keyguard/vault.kdbx",
            displayName = "vault.kdbx",
        )
        val encoded = json.encodeToString(FileLocation.serializer(), location)
        val tree = json.parseToJsonElement(encoded).jsonObject
        assertEquals("google_drive", tree["__type"]?.jsonPrimitive?.content)
        val grant = tree["account"]!!.jsonObject["grant"]!!.jsonObject
        assertEquals("refresh_token", grant["__type"]?.jsonPrimitive?.content)

        assertEquals(location, json.decodeFromString(FileLocation.serializer(), encoded))
    }

    @Test
    fun `a Google Drive location with a Play services grant round-trips`() {
        val location = FileLocation.GoogleDrive(
            account = playServicesAccount,
            fileId = "file-id",
            displayName = "vault.kdbx",
        )
        val encoded = json.encodeToString(FileLocation.serializer(), location)
        val grant = json.parseToJsonElement(encoded).jsonObject["account"]!!.jsonObject["grant"]!!.jsonObject
        assertEquals("google_play_services", grant["__type"]?.jsonPrimitive?.content)

        assertEquals(location, json.decodeFromString(FileLocation.serializer(), encoded))
    }

    @Test
    fun `the refresh token is redacted from string forms`() {
        val location = FileLocation.GoogleDrive(
            account = refreshTokenAccount,
            fileId = "file-id",
            displayName = "vault.kdbx",
        )
        assertFalse("secret-refresh-token" in location.toString())
        assertFalse("secret-refresh-token" in location.toGoogleDriveLocation().toString())
    }

    @Test
    fun `a location converts to the domain model and back`() {
        val location = FileLocation.GoogleDrive(
            account = refreshTokenAccount,
            fileId = "file-id",
            parentId = "folder-id",
            pathHint = "Keyguard/vault.kdbx",
            displayName = "vault.kdbx",
        )
        assertEquals(location, location.toGoogleDriveLocation().toFileLocation())
    }

    @Test
    fun `the domain model rejects blank ids`() {
        assertFailsWith<IllegalArgumentException> {
            GoogleDriveLocation.File(
                account = refreshTokenAccount,
                fileId = " ",
                fileName = "vault.kdbx",
            )
        }
        assertFailsWith<IllegalArgumentException> {
            GoogleDriveLocation.Folder(
                account = refreshTokenAccount,
                folderId = "",
                folderName = "Keyguard backups",
            )
        }
    }
}
