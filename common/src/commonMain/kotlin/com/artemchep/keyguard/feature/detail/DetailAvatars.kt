package com.artemchep.keyguard.feature.detail

import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.usecase.GetGravatar
import com.artemchep.keyguard.common.usecase.GetGravatarUrl
import com.artemchep.keyguard.feature.favicon.GravatarUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import org.koin.core.scope.Scope

internal fun Scope.detailAvatars() = DetailAvatars(get<GetGravatar>()(), get())

/** A previously resolved URL must disappear when the user disables Gravatar, even on a covered screen. */
internal class DetailAvatars(
    private val enabled: Flow<Boolean>,
    private val getUrl: GetGravatarUrl,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(
        scope: CoroutineScope,
        email: String,
    ): StateFlow<GravatarUrl?> = enabled
        .distinctUntilChanged()
        .mapLatest { allowed ->
            if (allowed) getUrl(email).attempt().bind().getOrNull() else null
        }.stateIn(scope, SharingStarted.Lazily, null)
}
