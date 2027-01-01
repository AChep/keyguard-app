package com.artemchep.keyguard.feature.home.vault.screen.content

import arrow.core.Either
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.DGlobalUrlOverride
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.extract.LinkInfoExtractor
import com.artemchep.keyguard.common.service.placeholder.Placeholder
import com.artemchep.keyguard.common.service.placeholder.placeholderFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.job
import kotlin.time.Clock
import kotlin.time.Instant

private const val SECONDS_PER_MINUTE = 60L

internal data class CipherWebsites(
    val holders: List<Holder> = emptyList(),
    val connectableBookmarks: Set<String> = emptySet(),
    val pending: Boolean = false,
    val withheld: Boolean = false,
    val retry: (() -> Unit)? = null,
    val isCurrent: () -> Boolean = { true },
)

/** Inspect actual keys, including nested expressions, at the same point as the formatter. */
internal class DetailPlaceholderUsage(
    private val cipher: DSecret,
    private val now: Instant,
    private val allowSecrets: Boolean,
) : Placeholder {
    var withheld = false
        private set
    var expires: Instant? = null
        private set
    private var blocked = false

    suspend fun format(
        text: String,
        placeholders: List<Placeholder>,
    ): String? {
        if ('{' !in text) return text
        blocked = false
        val value = text.placeholderFormat(listOf(this) + placeholders)
        return value.takeUnless { blocked }
    }

    override fun get(key: String): IO<String?>? {
        // Once withheld, no later provider should run or trigger the raw URI fallback.
        if (!allowSecrets && (blocked || isProtected(key))) {
            blocked = true
            withheld = true
            return io(null)
        }
        val seconds = refreshPeriod(key.lowercase())
        if (seconds != null && seconds > 0) {
            val time = now.epochSeconds
            val renewal = Instant.fromEpochSeconds(time - time % seconds + seconds)
            if (renewal < (expires ?: Instant.DISTANT_FUTURE)) expires = renewal
        }
        return null
    }

    private fun refreshPeriod(name: String): Long? = when {
        name == "otp" -> when (val token = cipher.login?.totp?.token) {
            is TotpToken.TotpAuth -> token.period
            is TotpToken.SteamAuth -> token.period
            is TotpToken.MobileAuth -> token.period
            else -> null
        }

        name.startsWith("dt_") -> if (name.endsWith("simple") || name.endsWith("second")) 1L else SECONDS_PER_MINUTE

        else -> null
    }

    // Use the same case comparison as the providers, including for non-ASCII names.
    private fun isProtected(key: String): Boolean = when {
        key.startsWith("s:", ignoreCase = true) -> {
            val fieldName = key.substringAfter(':')
            cipher.fields.firstOrNull { it.name.equals(fieldName, ignoreCase = true) }
                ?.type == DSecret.Field.Type.Hidden
        }

        else -> key.equals("password", ignoreCase = true) ||
            key.equals("otp", ignoreCase = true) ||
            key.equals("notes", ignoreCase = true)
    }
}

/** A shortcut and its rows always observe the same currently resolved launch targets. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun DSecret.detailWebsites(
    scope: CoroutineScope,
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    services: CipherContentServices,
    overrides: Flow<List<DGlobalUrlOverride>>,
    allowSecrets: Flow<Boolean>,
): StateFlow<CipherWebsites> {
    val initial = CipherWebsites(pending = uris.isNotEmpty())
    val hasBookmarks = !sshKey?.bookmarks.isNullOrEmpty()
    if (!hasBookmarks && uris.isEmpty()) return MutableStateFlow(initial)
    val bookmarks = flow {
        emit(emptySet())
        if (hasBookmarks) {
            val urls = sshBookmarkConnectableUrlsIo(linkInfoExtractors, this@detailWebsites)
                .attempt().bind().getOrNull().orEmpty()
            if (urls.isNotEmpty()) emit(urls)
        }
    }
    val retry = MutableStateFlow(0)
    val websites = if (uris.isEmpty()) {
        flowOf(initial)
    } else {
        retry.flatMapLatest { attempt ->
            fun retryAction(job: Job): () -> Unit = {
                if (job.isActive) retry.compareAndSet(attempt, attempt + 1)
            }
            combine(overrides, allowSecrets, ::Pair)
                .distinctUntilChanged()
                .transformLatest { (rules, allowed) ->
                    val job = currentCoroutineContext().job
                    emit(initial)
                    emitAll(
                        resolvedWebsites(
                            linkInfoExtractors = linkInfoExtractors,
                            services = services,
                            rules = rules,
                            allowed = allowed,
                            retry = retryAction(job),
                        ),
                    )
                }
                .onStart { emit(initial) }
                .catch {
                    // An override repository failure also invalidates the old launch targets.
                    emit(CipherWebsites(retry = retryAction(currentCoroutineContext().job)))
                    awaitCancellation()
                }
        }
    }
    return combine(websites, bookmarks) { urls, ssh ->
        urls.copy(connectableBookmarks = ssh)
    }.stateIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), initial)
}

/** The resolution job owns the authority of its links until they expire or inputs change. */
private fun DSecret.resolvedWebsites(
    linkInfoExtractors: List<LinkInfoExtractor<LinkInfo, LinkInfo>>,
    services: CipherContentServices,
    rules: List<DGlobalUrlOverride>,
    allowed: Boolean,
    retry: () -> Unit,
) = flow {
    val job = currentCoroutineContext().job
    while (true) {
        val now = Clock.System.now()
        val usage = DetailPlaceholderUsage(this@resolvedWebsites, now, allowed)
        val result = cipherUriHoldersIo(
            linkInfoExtractors = linkInfoExtractors,
            services = services,
            now = now,
            cipher = this@resolvedWebsites,
            urlOverrides = rules,
            usage = usage,
        ).attempt().bind()
        val until = usage.expires
        val active = { job.isActive && (until == null || Clock.System.now() < until) }
        val resolved = when (result) {
            is Either.Left -> CipherWebsites(
                retry = retry,
                isCurrent = active,
            )

            is Either.Right -> CipherWebsites(
                holders = result.value,
                withheld = usage.withheld,
                isCurrent = active,
            )
        }
        emit(resolved)
        if (until == null || result is Either.Left) awaitCancellation()
        delay(until - Clock.System.now())
    }
}
