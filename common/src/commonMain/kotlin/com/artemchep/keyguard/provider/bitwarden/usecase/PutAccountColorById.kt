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
import com.artemchep.keyguard.common.usecase.PutAccountColorById
import com.artemchep.keyguard.common.model.ArgbColor
import com.artemchep.keyguard.common.util.toHex
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.avatarColor
import com.artemchep.keyguard.provider.bitwarden.api.builder.api
import com.artemchep.keyguard.provider.bitwarden.api.builder.avatar
import com.artemchep.keyguard.provider.bitwarden.entity.AvatarRequestEntity
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenProfileRepository
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import com.artemchep.keyguard.provider.bitwarden.usecase.util.withRefreshableAccessToken
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import kotlinx.serialization.json.Json

/**
 * @author Artem Chepurnyi
 */
class PutAccountColorByIdImpl internal constructor(
    db: VaultDatabaseManager,
    logRepository: LogRepository,
    tokenRepository: ServiceTokenRepository,
    profileRepository: BitwardenProfileRepository,
    putBitwardenAccountColorById: PutBitwardenAccountColorByIdImpl,
    putKeePassAccountColorById: PutKeePassAccountColorById,
) : PutAccountColorById {
    companion object {
        private const val TAG = "PutAccountColor"
    }

    private val putAccountColorById = PutAccountSettingById<ArgbColor>(
        logRepository = logRepository,
        tokenRepository = tokenRepository,
        profileRepository = profileRepository,
        tag = TAG,
        changeLogSubject = "account color",
        putBitwarden = { color, token, profile ->
            putBitwardenAccountColorById(
                color = color,
                token = token,
                profile = profile,
            )
        },
        putKeePass = { color, token, profile ->
            putKeePassAccountColorById(
                color = color,
                token = token,
                profile = profile,
            )
        },
        putNative = { color, _, profile ->
            // Local to the profile row: nothing is sent anywhere.
            ioEffect { db.updateProfileField(profile) { BitwardenProfile.avatarColor.set(it, color.toHex()) } }
        },
    )

    override fun invoke(
        request: Map<AccountId, ArgbColor>,
    ): IO<Unit> = putAccountColorById(request)
}

internal class PutBitwardenAccountColorByIdImpl(
    private val base64Service: Base64Service,
    private val json: Json,
    private val httpClientProvider: BitwardenHttpClientProvider,
    private val db: VaultDatabaseManager,
) {
    operator fun invoke(
        color: ArgbColor,
        token: BitwardenToken,
        profile: BitwardenProfile,
    ) = ioEffect {
        val colorHexString = color.toHex()

        val request = AvatarRequestEntity(
            avatarColor = colorHexString,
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
            serverEnv.api.accounts.avatar(
                httpClient = httpClientProvider.client(serverEnv),
                env = serverEnv,
                token = accessToken,
                model = request,
            )
        }

        // TODO: Instead of using cached profile model, use the one returned
        //  from the avatar update call.
        db.updateProfileField(profile) { BitwardenProfile.avatarColor.set(it, colorHexString) }
    }
}

internal interface PutKeePassAccountColorById {
    operator fun invoke(
        color: ArgbColor,
        token: KeePassToken,
        profile: BitwardenProfile,
    ): IO<Unit>
}

internal class PutKeePassAccountColorByIdImpl(
    private val db: VaultDatabaseManager,
    private val base64Service: Base64Service,
    private val fileService: FileService,
    private val webDavClientFactory: WebDavClientFactory,
    private val s3ClientFactory: S3ClientFactory,
    private val googleDriveClientFactory: GoogleDriveClientFactory,
    private val stagingSpoolFactory: StagingSpoolFactory,
) : PutKeePassAccountColorById {
    override operator fun invoke(
        color: ArgbColor,
        token: KeePassToken,
        profile: BitwardenProfile,
    ): IO<Unit> = ioEffect {
        val colorHexString = color.toHex()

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
                color = colorHexString,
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
                "KeePass database was modified externally while changing account color.",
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

        db.updateProfileField(profile) { BitwardenProfile.avatarColor.set(it, colorHexString) }
    }
}
