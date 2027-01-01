package com.artemchep.keyguard.apple.applink

import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.DetailSession
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.apple.core.sessionKoin
import com.artemchep.keyguard.common.service.browser.PhoneReview
import com.artemchep.keyguard.common.service.browser.PhoneShare
import com.artemchep.keyguard.common.service.browser.PhoneShareState
import com.artemchep.keyguard.common.service.browser.phoneShare
import com.artemchep.keyguard.feature.home.vault.screen.showAccessDialog
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import kotlinx.coroutines.launch
import org.koin.core.scope.Scope

class PhoneShareLogin(
    val id: String,
    val title: String,
    val accountId: String,
    val account: String,
    val matches: Boolean,
    val suggested: Boolean,
)

class PhoneShareSnapshot internal constructor(
    state: PhoneShareState,
    val request: Int,
) {
    val stage = state.stage.name
    val digits = state.digits.orEmpty()
    val origin = state.review?.origin.orEmpty()
    val url = state.review?.url
    val username = state.review?.username == true
    val password = state.review?.password == true
    val grantMinutes = state.review?.grantMinutes ?: 0
    val canExtend = state.review?.canExtend == true
    val matches: List<PhoneShareLogin>
    val suggestions: List<PhoneShareLogin>
    private val accounts: Map<String, List<PhoneShareLogin>>

    init {
        val logins = state.review?.logins.orEmpty().mapIndexedNotNull { index, login ->
            if (!canExtend && !login.offered) return@mapIndexedNotNull null
            PhoneShareLogin(
                id = index.toString(),
                title = login.title,
                accountId = login.accountId,
                account = login.account,
                matches = login.matches,
                suggested = login.suggested,
            )
        }
        matches = logins.filter { it.matches }
        suggestions = logins.filter { it.suggested }
        accounts = if (canExtend) logins.groupBy { it.accountId } else emptyMap()
    }

    fun scope(accountId: String): List<PhoneShareLogin> = accounts[accountId].orEmpty()
}

/** Only the review currently shown can be answered. */
class PhoneShareSession internal constructor(
    private val context: CoreContext,
    private val interceptor: (Scope) -> (NavigationIntent) -> Boolean,
) {
    private class Actions(
        val owner: PhoneShare,
        val state: PhoneShareState,
        val request: Int,
    )

    private val session = DetailSession<PhoneShareSnapshot, Actions>()

    fun observe(
        onChange: (PhoneShareSnapshot) -> Unit,
        onSeconds: (Int) -> Unit,
        onClose: () -> Unit,
    ): KeyguardCancellable = session.observe(onChange, onClose) { publish, finish ->
        val tick = session.gated(onSeconds)
        context.launchSessionObserver(onLocked = finish) { vault ->
            val owner = vault.sessionKoin.phoneShare(this)
            launch { owner.seconds.collectOnMain(tick) }
            var request = 0
            var review: PhoneReview? = null
            owner.state.collect { state ->
                if (review !== state.review) {
                    review = state.review
                    request++
                }
                val snapshot = PhoneShareSnapshot(state, request)
                context.publishOnMain {
                    if (owner.state.value !== state) return@publishOnMain
                    publish(snapshot, Actions(owner, state, request))
                    state.unlock?.showAccessDialog { interceptor(vault.sessionKoin)(it) }
                }
            }
        }
    }

    fun scan(value: String) = session.withActions { it.owner.scan(value) }

    fun confirm() = session.withActions { it.state.confirm?.invoke() }

    fun decide(
        request: Int,
        login: String?,
        selection: List<String>,
    ) = session.withActions { actions ->
        val review = actions.state.review ?: return@withActions
        if (actions.request != request || actions.owner.state.value.review !== review) return@withActions
        val selected = login?.toIntOrNull()?.let(review.logins::getOrNull)
        val items = selection.map { review.logins[it.toInt()] }
        review.decide(selected, items)
    }

    fun end() = session.withActions { it.owner.end() }

    fun close() = session.close()
}
