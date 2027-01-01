package com.artemchep.keyguard.feature.send.view

import arrow.core.Either
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.usecase.GetEnvSendUrl
import com.artemchep.keyguard.common.usecase.SendUrlRequest
import io.ktor.http.Url
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

internal sealed interface SendPublicUrl {
    data object Pending : SendPublicUrl

    class Ready(val url: String) : SendPublicUrl {
        val host = Url(url).host
    }

    class Failed(val retry: () -> Unit) : SendPublicUrl
}

/** Identity distinguishes a new request even when a previous key is restored. */
internal class SendLink(val request: SendUrlRequest) {
    private val retry = MutableStateFlow(0)

    fun stateFor(result: SendUrlResult?): SendPublicUrl =
        if (result?.link === this) result.state else SendPublicUrl.Pending

    @OptIn(ExperimentalCoroutinesApi::class)
    fun resolve(resolver: GetEnvSendUrl): Flow<SendPublicUrl> = retry.transformLatest { attempt ->
        emit(SendPublicUrl.Pending)
        val url = Either.catch {
            val value = resolver(request).bind()
            require(value.isNotBlank())
            SendPublicUrl.Ready(value)
        }.getOrNull()
        emit(url ?: SendPublicUrl.Failed { retry.compareAndSet(attempt, attempt + 1) })
    }
}

internal class SendUrlResult(
    val link: SendLink,
    val state: SendPublicUrl,
)

/** One result for both shortcuts, the header and the row. Discard it on last unsubscribe. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<SendLink?>.publicUrls(
    scope: CoroutineScope,
    resolver: GetEnvSendUrl,
) = distinctUntilChanged()
    .flatMapLatest { link ->
        if (link == null) {
            flowOf(null)
        } else {
            link.resolve(resolver).map { SendUrlResult(link, it) }
        }
    }.stateIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)
