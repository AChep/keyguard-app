package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.feature.sharing.ShareGrant
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.keyguard.transport.KtorRelayDialer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.qualifier.named
import org.koin.core.scope.Scope
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** Resolve in the unlocked vault scope on either phone platform. */
fun Scope.phoneShare(
    scope: CoroutineScope,
    onConfirmed: suspend () -> Unit = {},
) = PhoneShare(
    scope,
    get(),
    PhoneShareChannel(
        KtorRelayDialer(get(named("curl")), KeyguardRelayDefaults.endpoint(null, null)),
        get(),
    ),
    PhoneShareVault(get(), get(), get(), browserLoginMatcher()),
    onConfirmed,
)

enum class PhoneStage { SCAN, CONNECTING, CODE, CONFIRM, READY, REVIEW, CHECKING, EMPTY, ENDED, FAILED }

/** Use the same parsed origin for matching and review. The browser still supplies the address. */
internal fun ShareMessage.Fill.page(): BrowserPage = SharePeer.validate {
    val page = requireNotNull(BrowserPage.parse(url))
    require(url.startsWith(page.origin + "/") && page.url.user == null && page.url.password == null)
    page
}

class PhoneReview internal constructor(
    request: ShareMessage.Fill,
    val canExtend: Boolean,
    val logins: List<PhoneLogin>,
    val decide: (PhoneLogin?, List<PhoneLogin>) -> Unit,
) {
    val url = request.url
    val origin = request.page().origin
    val username = request.username
    val password = request.password
    val grantMinutes = ShareGrant.GRANT_MS.milliseconds.inWholeMinutes.toInt()
}

data class PhoneShareState(
    val stage: PhoneStage = PhoneStage.SCAN,
    val digits: String? = null,
    val confirm: (() -> Unit)? = null,
    val review: PhoneReview? = null,
    val unlock: ShareUnlock? = null,
) {
    override fun toString() = "PhoneShareState($stage)"
}

/** Main-confined, single-use connection. */
class PhoneShare internal constructor(
    private val scope: CoroutineScope,
    private val session: GetVaultSession,
    private val channel: PhoneShareChannel,
    private val vault: PhoneShareVault,
    private val onConfirmed: suspend () -> Unit = {},
) {
    private val mutable = MutableStateFlow(PhoneShareState())
    val state: StateFlow<PhoneShareState> = mutable.asStateFlow()

    // A clock tick must not replace the current review or its actions.
    private val remaining = MutableStateFlow(0)
    val seconds = remaining.asStateFlow()
    private var job: Job? = null
    private val key = session.valueOrNull as? MasterSession.Key

    fun scan(raw: String) {
        if (mutable.value.stage != PhoneStage.SCAN) return
        mutable.value = PhoneShareState(PhoneStage.CONNECTING)
        job = scope.launch(Dispatchers.Main.immediate) {
            val result = runCatchingUnlessCancelled { run(raw) }
            if (mutable.value.stage !in listOf(PhoneStage.EMPTY, PhoneStage.ENDED)) {
                mutable.value = PhoneShareState(if (result.isSuccess) PhoneStage.ENDED else PhoneStage.FAILED)
            }
        }
    }

    internal suspend fun awaitCompletion() {
        state.first { it.stage == PhoneStage.ENDED || it.stage == PhoneStage.EMPTY || it.stage == PhoneStage.FAILED }
        // An empty result still needs to be sent and the peer may be closing.
        job?.join()
    }

    fun end() {
        job?.cancel()
        mutable.value = PhoneShareState(PhoneStage.ENDED)
    }

    private suspend fun run(raw: String) = coroutineScope {
        val owner = checkNotNull(key)
        checkCurrent()
        val start = wall()
        val mark = TimeSource.Monotonic.markNow()
        val invite = ShareInvite.parse(raw, start)
        val grant = ShareGrant(invite.expires - start)
        fun elapsed() = maxOf(mark.elapsedNow().inWholeMilliseconds, wall() - start)
        val timer = launch {
            while (!grant.ended) {
                val left = grant.remaining(elapsed())
                check(left > 0)
                remaining.value = ((left + SECOND - 1) / SECOND).toInt()
                delay(minOf(SECOND, left))
            }
            // Allow the final response to reach the browser, even if it never acknowledges it.
            delay(SharePeer.IDLE_MS)
            error("Browser did not close the session")
        }
        val lock = launch {
            owner.session.active.first { !it }
            error("Locked")
        }
        val account = launch { vault.watch(grant) }
        try {
            channel.connect(invite) { peer, digits ->
                exchange(peer, grant, digits, ::elapsed)
            }
        } finally {
            invite.secret.fill(0)
            grant.end()
            timer.cancel()
            remaining.value = 0
            lock.cancel()
            account.cancel()
        }
    }

    private suspend fun exchange(
        peer: SharePeer,
        grant: ShareGrant,
        digits: String,
        now: () -> Long,
    ) {
        mutable.value = mutable.value.copy(stage = PhoneStage.CODE, digits = digits)
        peer.awaitVerification()
        val confirmation = CompletableDeferred<Unit>()
        mutable.value = mutable.value.copy(stage = PhoneStage.CONFIRM, confirm = { confirmation.complete(Unit) })
        confirmation.await()
        checkCurrent()
        onConfirmed()
        checkCurrent()
        check(grant.remaining(now()) > 0)
        var response: ShareMessage = ShareMessage.Ready
        while (true) {
            mutable.value = PhoneShareState(PhoneStage.READY)
            val request = peer.nextFill(response)
            grant.begin(request.id, now())
            val result = review(request, grant, now)
            checkCurrent()
            response = result
            if (result.remaining == 0L) {
                peer.write(response)
                if (mutable.value.stage != PhoneStage.EMPTY) mutable.value = PhoneShareState(PhoneStage.ENDED)
                // Keep the room open until the browser completes its local document check.
                awaitCancellation()
            }
        }
    }

    private suspend fun review(
        request: ShareMessage.Fill,
        grant: ShareGrant,
        now: () -> Long,
    ): ShareMessage.FillResult {
        val choice = choose(request, grant)
        val item = choice.login
        if (item != null) {
            mutable.value = PhoneShareState(PhoneStage.CHECKING)
            val current = vault.resolve(request, grant, item)
            checkCurrent()
            if (current != null) {
                return ShareMessage.FillResult(
                    request.id,
                    grant.approve(request.id, item.ref, choice.scope.map { it.ref }.toSet(), now()),
                    ShareMessage.Values(
                        current.username?.takeIf { request.username && it.isNotEmpty() },
                        current.password?.takeIf { request.password && it.isNotEmpty() },
                    ),
                )
            }
        }
        return ShareMessage.FillResult(request.id, grant.decline(request.id, now()), ShareMessage.Values(null, null))
    }

    private suspend fun choose(
        request: ShareMessage.Fill,
        grant: ShareGrant,
    ): Decision {
        while (true) {
            val logins = vault.choices(request, grant)
            if (logins.none { it.offered }) {
                mutable.value = PhoneShareState(PhoneStage.EMPTY)
                return Decision(null, emptyList())
            }
            val decision = CompletableDeferred<Decision>()
            val review = PhoneReview(request, grant.account == null, logins) { selected, scope ->
                decision.complete(Decision(selected, scope.toList()))
            }
            mutable.value = PhoneShareState(PhoneStage.REVIEW, review = review)
            val choice = decision.await()
            val item = choice.login
            if (item != null) {
                check(item in logins && item.offered && logins.toSet().containsAll(choice.scope))
                // Dismissing verification starts a fresh review within the original deadline.
                if (item.reprompt && !unlock()) continue
            }
            return choice
        }
    }

    // A timed grant never carries authentication from one fill to the next.
    private suspend fun unlock(): Boolean {
        val unlock = ShareUnlock()
        mutable.value = PhoneShareState(PhoneStage.CHECKING, unlock = unlock)
        val allowed = unlock.await()
        checkCurrent()
        return allowed
    }

    private suspend fun checkCurrent() {
        currentCoroutineContext().ensureActive()
        check(session.valueOrNull === key && key?.session?.active?.value == true)
    }

    private class Decision(
        val login: PhoneLogin?,
        val scope: List<PhoneLogin>,
    )

    private companion object {
        const val SECOND = 1_000L
        const val HEARTBEAT_TIMEOUT = 30_000L
        fun wall() = Clock.System.now().toEpochMilliseconds()
    }
}
