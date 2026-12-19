package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DownloadAttachmentRequestData
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOrganization
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.feature.home.vault.screen.content.unusedService
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenOrganizationRepository
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenProfileRepository
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.transport.BitwardenHttpClientProvider
import com.artemchep.keyguard.test.createBitwardenToken
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json

class DownloadAttachmentMetadataCancellationTest {
    @Test
    fun `cancelled metadata lookup does not return the saved URL`() = runTest {
        val cancelled = CancellationException("Stopped fetching metadata")
        var thrown: CancellationException? = null
        launch {
            val caller = coroutineContext.job
            thrown = assertFailsWith<CancellationException> {
                lookup {
                    caller.cancel(cancelled)
                    throw cancelled
                }
            }
        }.join()
        assertSame(cancelled, thrown)
    }

    @Test
    fun `network failures still allow the saved URL while the caller is active`() = runTest {
        val saved = DownloadAttachmentRequestData.UrlSource(
            url = "https://example.com/saved",
            urlIsOneTime = false,
        )
        assertEquals(saved, lookup { throw IOException("Offline") }.source)
        assertEquals(saved, lookup { throw CancellationException("Connection closed") }.source)
    }

    private suspend fun lookup(httpClientProvider: BitwardenHttpClientProvider): AttachmentMetadataData {
        val token = createBitwardenToken()
        val base64 = Base64ServiceImpl()
        val profile = BitwardenProfile(
            accountId = token.id,
            profileId = "profile",
            name = "User",
            email = token.user.email,
            keyBase64 = base64.encodeToString(ByteArray(64)),
            privateKeyBase64 = base64.encodeToString(ByteArray(32)),
            masterPasswordHint = null,
        )
        val profiles = unusedService<BitwardenProfileRepository>()
        val organizations = unusedService<BitwardenOrganizationRepository>()
        val metadata = DownloadAttachmentMetadataBitwardenImpl(
            tokenRepository = unusedService(),
            cipherRepository = unusedService(),
            profileRepository = object : BitwardenProfileRepository by profiles {
                override fun getById(id: AccountId) = flowOf(profile)
            },
            organizationRepository = object : BitwardenOrganizationRepository by organizations {
                override fun getByAccountId(id: AccountId) = io(emptyList<BitwardenOrganization>())
            },
            databaseManager = unusedService(),
            cipherEncryptor = unusedService(),
            base64Service = base64,
            json = Json,
            httpClientProvider = httpClientProvider,
        )
        val attachment = BitwardenCipher.Attachment.Remote(
            id = "attachment",
            url = "https://example.com/saved",
            fileName = "file.pdf",
            keyBase64 = null,
            size = 1L,
        )

        return metadata.getLatestAttachmentDataBitwarden(
            remoteCipherId = "remote",
            attachmentId = attachment.id,
            token = token,
            cipher = testBitwardenCipher("cipher", accountId = token.id).copy(keyBase64 = null),
            attachment = attachment,
        ).bind()
    }
}
