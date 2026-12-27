package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.FolderHierarchyMode
import com.artemchep.keyguard.core.store.bitwarden.ServiceToken
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import com.artemchep.keyguard.test.createNativeAccountToken
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ResolveFolderHierarchyModeTest {
    @Test
    fun `native account uses parent id mode`() = runTest {
        val accountId = AccountId("native")
        val resolver = resolver(createNativeAccountToken(accountId.id))

        assertEquals(
            FolderHierarchyMode.ParentId,
            resolver(accountId).bind(),
        )
    }

    @Test
    fun `missing account fails instead of guessing a mode`() = runTest {
        val resolver = resolver()

        assertFailsWith<IllegalStateException> {
            resolver(AccountId("missing")).bind()
        }
    }

    private fun resolver(
        vararg tokens: ServiceToken,
    ) = ResolveFolderHierarchyModeImpl(
        tokenRepository = FolderModeTokenRepository(tokens.toList()),
    )
}

private class FolderModeTokenRepository(
    private val tokens: List<ServiceToken>,
) : ServiceTokenRepository {
    override fun get(): Flow<List<ServiceToken>> = flowOf(tokens)

    override fun getById(id: AccountId): IO<ServiceToken?> = {
        tokens.firstOrNull { token -> token.id == id.id }
    }

    override fun put(model: ServiceToken): IO<Unit> = {
        error("Not used by this test.")
    }
}
