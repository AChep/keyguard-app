package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.exception.KeePassDatabaseModifiedExternallyException
import app.keemobile.kotpass.database.modifiers.modifyMeta
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.keepass.getKeePassDatabaseMetadata
import com.artemchep.keyguard.common.service.keepass.openKeePassDatabase
import com.artemchep.keyguard.common.service.keepass.saveKeePassDatabase
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.s3.S3ClientFactory
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.common.service.webdav.WebDavClientFactory
import com.artemchep.keyguard.common.usecase.PutAccountNameById
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.name
import com.artemchep.keyguard.provider.bitwarden.api.builder.api
import com.artemchep.keyguard.provider.bitwarden.api.builder.profile
import com.artemchep.keyguard.provider.bitwarden.entity.ProfileRequestEntity
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenProfileRepository
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import com.artemchep.keyguard.provider.bitwarden.usecase.util.withRefreshableAccessToken
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import kotlinx.serialization.json.Json

/**
 * @author Artem Chepurnyi
 */
class PutAccountNameByIdImpl internal constructor(
    db: VaultDatabaseManager,
    logRepository: LogRepository,
    tokenRepository: ServiceTokenRepository,
    profileRepository: BitwardenProfileRepository,
    putBitwardenAccountNameById: PutBitwardenAccountNameByIdImpl,
    putKeePassAccountNameById: PutKeePassAccountNameById,
) : PutAccountNameById {
    companion object {
        private const val TAG = "PutAccountNameById"
    }

    private val putAccountNameById = PutAccountSettingById<String>(
        logRepository = logRepository,
        tokenRepository = tokenRepository,
        profileRepository = profileRepository,
        tag = TAG,
        changeLogSubject = "account name",
        putBitwarden = { accountName, token, profile ->
            putBitwardenAccountNameById(
                accountName = accountName,
                token = token,
                profile = profile,
            )
        },
        putKeePass = { accountName, token, profile ->
            putKeePassAccountNameById(
                accountName = accountName,
                token = token,
                profile = profile,
            )
        },
        putNative = { accountName, _, profile ->
            // Local to the profile row: nothing is sent anywhere.
            ioEffect { db.updateProfileField(profile) { it.copy(name = accountName, useNativePersonName = false) } }
        },
    )

    override fun invoke(
        request: Map<AccountId, String>,
    ): IO<Unit> = putAccountNameById(request)
}

internal class PutBitwardenAccountNameByIdImpl(
    private val base64Service: Base64Service,
    private val json: Json,
    private val httpClientProvider: BitwardenHttpClientProvider,
    private val db: VaultDatabaseManager,
) {
    operator fun invoke(
        accountName: String,
        token: BitwardenToken,
        profile: BitwardenProfile,
    ) = ioEffect {
        val request = ProfileRequestEntity(
            culture = profile.culture.takeIf { it.isNotBlank() },
            name = accountName,
            masterPasswordHint = profile.masterPasswordHint?.takeIf { it.isNotBlank() },
        )
        withRefreshableAccessToken(
            base64Service = base64Service,
            httpClient = httpClientProvider.client(token.env.back()),
            json = json,
            db = db,
            user = token,
        ) { latestUser ->
            val serverEnv = latestUser.env.back()
            val accessToken = requireNotNull(latestUser.token).accessToken
            serverEnv.api.accounts.profile(
                httpClient = httpClientProvider.client(serverEnv),
                env = serverEnv,
                token = accessToken,
                model = request,
            )
        }

        // TODO: Instead of using cached profile model, use the one returned
        //  from the avatar update call.
        db.updateProfileField(profile) { BitwardenProfile.name.set(it, accountName) }
    }
}

internal interface PutKeePassAccountNameById {
    operator fun invoke(
        accountName: String,
        token: KeePassToken,
        profile: BitwardenProfile,
    ): IO<Unit>
}

internal class PutKeePassAccountNameByIdImpl(
    private val db: VaultDatabaseManager,
    private val base64Service: Base64Service,
    private val fileService: FileService,
    private val webDavClientFactory: WebDavClientFactory,
    private val s3ClientFactory: S3ClientFactory,
    private val googleDriveClientFactory: GoogleDriveClientFactory,
    private val stagingSpoolFactory: StagingSpoolFactory,
) : PutKeePassAccountNameById {
    override operator fun invoke(
        accountName: String,
        token: KeePassToken,
        profile: BitwardenProfile,
    ): IO<Unit> = ioEffect {
        val metadataBefore = getKeePassDatabaseMetadata(
            fileService = fileService,
            token = token,
            webDavClientFactory = webDavClientFactory,
            s3ClientFactory = s3ClientFactory,
            googleDriveClientFactory = googleDriveClientFactory,
        )
        val curDatabase = openKeePassDatabase(
            token = token,
            fileService = fileService,
            base64Service = base64Service,
            webDavClientFactory = webDavClientFactory,
            s3ClientFactory = s3ClientFactory,
            googleDriveClientFactory = googleDriveClientFactory,
        )
        check(db.get().bind().recognizesDatabase(token, curDatabase)) {
            "Cannot verify KeePass database identity."
        }
        val newDatabase = curDatabase.modifyMeta {
            copy(
                name = accountName,
            )
        }
        val metadataAfter = getKeePassDatabaseMetadata(
            fileService = fileService,
            token = token,
            webDavClientFactory = webDavClientFactory,
            s3ClientFactory = s3ClientFactory,
            googleDriveClientFactory = googleDriveClientFactory,
        ).takeIf { candidate ->
            metadataBefore != null &&
                    candidate != null &&
                    metadataBefore.isComparableWith(candidate)
        }
        if (
            metadataBefore != null &&
            metadataAfter != null &&
            metadataBefore.differsFrom(metadataAfter)
        ) {
            throw KeePassDatabaseModifiedExternallyException(
                "KeePass database was modified externally while changing account name.",
            )
        }
        saveKeePassDatabase(
            fileService = fileService,
            token = token,
            database = newDatabase,
            base64Service = base64Service,
            webDavClientFactory = webDavClientFactory,
            s3ClientFactory = s3ClientFactory,
            googleDriveClientFactory = googleDriveClientFactory,
            expectedMetadata = metadataAfter,
            stagingSpoolFactory = stagingSpoolFactory,
        )

        db.updateProfileField(profile) { BitwardenProfile.name.set(it, accountName) }
    }
}
