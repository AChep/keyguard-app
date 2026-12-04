package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAuthRequest
import com.artemchep.keyguard.common.service.authrequest.AuthRequestEvents
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.wordlist.WordlistService
import com.artemchep.keyguard.common.usecase.DeviceIdUseCase
import com.artemchep.keyguard.common.usecase.GetAuthRequestById
import com.artemchep.keyguard.common.usecase.GetAuthRequests
import com.artemchep.keyguard.common.usecase.RespondToAuthRequest
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.nativecrypto.NativeCryptoPrimitives
import com.artemchep.keyguard.nativecrypto.NativeRsaOaepHash
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.api.builder.ServerEnvApi
import com.artemchep.keyguard.provider.bitwarden.api.builder.api
import com.artemchep.keyguard.provider.bitwarden.api.builder.getById
import com.artemchep.keyguard.provider.bitwarden.api.builder.list
import com.artemchep.keyguard.provider.bitwarden.api.builder.respond
import com.artemchep.keyguard.provider.bitwarden.entity.AuthRequestEntity
import com.artemchep.keyguard.provider.bitwarden.entity.request.AuthRequestUpdateRequest
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenProfileRepository
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenTokenRepository
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import com.artemchep.keyguard.provider.bitwarden.usecase.util.withRefreshableAccessToken
import io.ktor.client.HttpClient
import kotlin.time.Clock
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json

class GetAuthRequestsImpl internal constructor(
    private val client: BitwardenAuthRequestClient,
) : GetAuthRequests {
    override fun invoke(
        accountId: AccountId,
    ): IO<List<DAuthRequest>> = ioEffect {
        val now = Clock.System.now()
        client.list(accountId)
            .filter { request -> !request.isAnswered && !request.isExpired(now) }
            .sortedByDescending { request -> request.creationDate }
    }
}

class GetAuthRequestByIdImpl internal constructor(
    private val client: BitwardenAuthRequestClient,
) : GetAuthRequestById {
    override fun invoke(
        accountId: AccountId,
        requestId: String,
    ): IO<DAuthRequest> = ioEffect {
        client.getById(accountId, requestId)
    }
}

class RespondToAuthRequestImpl internal constructor(
    private val client: BitwardenAuthRequestClient,
    private val authRequestEvents: AuthRequestEvents,
) : RespondToAuthRequest {
    override fun invoke(
        accountId: AccountId,
        requestId: String,
        approve: Boolean,
    ): IO<Unit> = ioEffect {
        client.respond(accountId, requestId, approve)
        authRequestEvents.onAuthResponse(accountId, requestId)
    }
}

/**
 * Talks to the `auth-requests` endpoints of the server of a
 * Bitwarden account.
 */
class BitwardenAuthRequestClient(
    private val tokenRepository: BitwardenTokenRepository,
    private val profileRepository: BitwardenProfileRepository,
    private val deviceIdUseCase: DeviceIdUseCase,
    private val cryptoGenerator: CryptoGenerator,
    private val wordlistService: WordlistService,
    private val base64Service: Base64Service,
    private val json: Json,
    private val httpClientProvider: BitwardenHttpClientProvider,
    private val db: VaultDatabaseManager,
) {
    private class Session(
        val api: ServerEnvApi.AuthRequests,
        val env: ServerEnv,
        val httpClient: HttpClient,
        val accessToken: String,
    )

    internal suspend fun list(
        accountId: AccountId,
    ): List<DAuthRequest> {
        val entities = withSession(accountId) { session ->
            session.api.list(
                httpClient = session.httpClient,
                env = session.env,
                token = session.accessToken,
            ).data
        }
        val profile = getProfile(accountId)
        val wordList = wordlistService.get().bind()
        return entities.map { entity ->
            entity.toDomain(accountId, profile, wordList)
        }
    }

    internal suspend fun getById(
        accountId: AccountId,
        requestId: String,
    ): DAuthRequest {
        val entity = fetch(accountId, requestId)
        val profile = getProfile(accountId)
        val wordList = wordlistService.get().bind()
        return entity.toDomain(accountId, profile, wordList)
    }

    internal suspend fun respond(
        accountId: AccountId,
        requestId: String,
        approve: Boolean,
    ) {
        val request = AuthRequestUpdateRequest(
            key = responseKey(accountId, requestId, approve),
            deviceIdentifier = deviceIdUseCase().bind(),
            requestApproved = approve,
        )
        withSession(accountId) { session ->
            session.api.respond(
                httpClient = session.httpClient,
                env = session.env,
                token = session.accessToken,
                id = requestId,
                model = request,
            )
        }
    }

    private suspend fun fetch(
        accountId: AccountId,
        requestId: String,
    ): AuthRequestEntity = withSession(accountId) { session ->
        session.api.getById(
            httpClient = session.httpClient,
            env = session.env,
            token = session.accessToken,
            id = requestId,
        )
    }

    private suspend fun responseKey(
        accountId: AccountId,
        requestId: String,
        approve: Boolean,
    ): String {
        // A denial carries no key. Vaultwarden still requires
        // the field, so send an empty one.
        if (!approve) {
            return ""
        }
        // Encrypt the key with the public key the server holds now, not
        // with one the caller has shown before.
        val entity = fetch(accountId, requestId)
        return encryptUserKey(
            publicKeyBase64 = entity.publicKey,
            profile = getProfile(accountId),
        )
    }

    private fun encryptUserKey(
        publicKeyBase64: String,
        profile: BitwardenProfile,
    ): String {
        val encryptedKey = NativeCryptoPrimitives.rsaOaepEncrypt(
            publicKeySpki = base64Service.decode(publicKeyBase64),
            plaintext = base64Service.decode(profile.keyBase64),
            hash = NativeRsaOaepHash.SHA_1,
        )
        val type = CipherEncryptor.Type.Rsa2048_OaepSha1_B64.type
        return type + "." + base64Service.encodeToString(encryptedKey)
    }

    private fun AuthRequestEntity.toDomain(
        accountId: AccountId,
        profile: BitwardenProfile,
        wordList: List<String>,
    ) = DAuthRequest(
        id = id,
        accountId = accountId,
        deviceType = requestDeviceType,
        ipAddress = requestIpAddress,
        creationDate = creationDate,
        responseDate = responseDate,
        fingerprint = cryptoGenerator.fingerprintPhrase(
            publicKey = base64Service.decode(publicKey),
            info = profile.email,
            wordList = wordList,
        ),
    )

    private suspend fun getProfile(
        accountId: AccountId,
    ): BitwardenProfile = profileRepository
        .getById(accountId)
        .first()
        .let { requireNotNull(it) { "Profile not found." } }

    private suspend fun <T> withSession(
        accountId: AccountId,
        block: suspend (Session) -> T,
    ): T {
        val token = tokenRepository.getById(accountId).bind()
        requireNotNull(token) { "Account not found." }
        return withRefreshableAccessToken(
            base64Service = base64Service,
            httpClient = httpClientProvider.client(token.env.back()),
            json = json,
            db = db,
            user = token,
        ) { latestUser ->
            val env = latestUser.env.back()
            val session = Session(
                api = env.api.authRequests,
                env = env,
                httpClient = httpClientProvider.client(env),
                accessToken = requireNotNull(latestUser.token).accessToken,
            )
            block(session)
        }
    }
}
