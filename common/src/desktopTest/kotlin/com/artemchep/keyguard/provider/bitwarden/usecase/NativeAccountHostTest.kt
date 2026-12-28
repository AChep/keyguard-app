package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.ServiceToken
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenProfileRepository
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import com.artemchep.keyguard.test.createNativeAccountToken
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals

/** A native account shows the name of its type where another account shows its server. */
class NativeAccountHostTest {
    private val tokens = listOf(
        createNativeAccountToken("private"),
        createNativeAccountToken("shared").copy(type = NativeAccountToken.Type.Shareable),
    )

    @Test
    fun `an account shows its vault type as its host`() = runTest {
        val accounts = GetAccountsImpl(
            tokenRepository = TestTokenRepository(tokens),
            context = LeContext(),
        )().first()

        assertEquals(
            mapOf("private" to "Private vault", "shared" to "Shared vault"),
            accounts.associate { it.id.id to it.host },
        )
    }

    @Test
    fun `a profile shows its vault type as its account's host`() = runTest {
        val window = object : WindowCoroutineScope {
            override val coroutineContext: CoroutineContext = backgroundScope.coroutineContext
        }
        val profiles = GetProfilesImpl(
            tokenRepository = TestTokenRepository(tokens),
            profileRepository = TestProfileRepository(tokens.map { profile(it.id) }),
            windowCoroutineScope = window,
            context = LeContext(),
        )().first()

        assertEquals(
            mapOf("private" to "Private vault", "shared" to "Shared vault"),
            profiles.associate { it.accountId to it.accountHost },
        )
    }
}

private fun profile(accountId: String) = BitwardenProfile(
    accountId = accountId,
    profileId = accountId,
    name = "Ann",
    keyBase64 = "",
    privateKeyBase64 = "",
    email = "",
    masterPasswordHint = null,
)

private class TestTokenRepository(private val tokens: List<ServiceToken>) : ServiceTokenRepository {
    override fun get(): Flow<List<ServiceToken>> = flowOf(tokens)

    override fun getById(id: AccountId): IO<ServiceToken?> = {
        tokens.firstOrNull { token -> token.id == id.id }
    }

    override fun put(model: ServiceToken): IO<Unit> = {
        error("Not used by this test.")
    }
}

private class TestProfileRepository(private val profiles: List<BitwardenProfile>) : BitwardenProfileRepository {
    override fun get(): Flow<List<BitwardenProfile>> = flowOf(profiles)

    override fun getById(id: AccountId): Flow<BitwardenProfile?> =
        flowOf(profiles.firstOrNull { profile -> profile.accountId == id.id })

    override fun put(model: BitwardenProfile): IO<Unit> = {
        error("Not used by this test.")
    }
}
