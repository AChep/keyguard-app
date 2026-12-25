package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.bitwarden.api.builder.buildHost
import com.artemchep.keyguard.provider.bitwarden.api.builder.buildWebVaultUrl
import com.artemchep.keyguard.provider.bitwarden.mapper.getHostName
import com.artemchep.keyguard.provider.bitwarden.mapper.labelRes
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenProfileRepository
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenTokenRepository
import com.artemchep.keyguard.provider.bitwarden.repository.ServiceTokenRepository
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.shareIn

/**
 * @author Artem Chepurnyi
 */
class GetProfilesImpl(
    private val tokenRepository: ServiceTokenRepository,
    private val profileRepository: BitwardenProfileRepository,
    private val windowCoroutineScope: WindowCoroutineScope,
    private val context: LeContext,
    private val dispatcher: CoroutineContext = Dispatchers.Default,
) : GetProfiles {
    companion object {
        private const val TAG = "GetProfiles"
    }

    private val sharedFlow = combine(
        tokenRepository.get(),
        profileRepository.get(),
    ) { tokens, profiles ->
        profiles
            .mapNotNull { profile ->
                val token = tokens.firstOrNull { it.id == profile.accountId }
                    ?: return@mapNotNull null
                when (token) {
                    is BitwardenToken -> {
                        val env = token.env.back()
                        profile.toDomain(
                            accountHost = env.buildHost(),
                        )
                    }
                    is KeePassToken -> {
                        val host = token.getHostName()
                        profile.toDomain(
                            accountHost = host,
                        )
                    }
                    is NativeAccountToken -> {
                        profile.toDomain(
                            accountHost = textResource(token.type.labelRes, context),
                        )
                    }
                }
            }
            .sorted()
    }
        .flowOn(dispatcher)
        .shareIn(windowCoroutineScope, SharingStarted.WhileSubscribed(5000L, replayExpirationMillis = 0), replay = 1)

    override fun invoke(): Flow<List<DProfile>> = sharedFlow
}
