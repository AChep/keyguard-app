package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.bitwarden.mapper.labelRes
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * @author Artem Chepurnyi
 */
class GetAccountsImpl(
    private val tokenRepository: ServiceTokenRepository,
    private val context: LeContext,
    private val dispatcher: CoroutineContext = Dispatchers.Default,
) : GetAccounts {
    companion object {
        private const val TAG = "GetAccounts"
    }

    override fun invoke(): Flow<List<DAccount>> = tokenRepository
        .get()
        .map { list ->
            // A native account shows the name of its type in place of a host.
            val nativeHosts = NativeAccountToken.Type.entries
                .associateWith { type -> textResource(type.labelRes, context) }
            list
                .map { token -> token.toDomain(nativeHost = nativeHosts::getValue) }
                .sorted()
        }
        .flowOn(dispatcher)
}
