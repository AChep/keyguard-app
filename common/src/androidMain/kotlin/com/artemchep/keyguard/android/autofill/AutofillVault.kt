package com.artemchep.keyguard.android.autofill

import arrow.optics.Getter
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.AutofillTarget
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.model.gett
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetSuggestions
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.usecase.GetUrlBlocks
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.filterHiddenProfiles
import com.artemchep.keyguard.di.resolve
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

/**
 * How long autofill and the fill keyboard keep the vault's items in memory
 * after the last subscriber of [sharedAutofillVaultFlow] leaves.
 */
const val AUTOFILL_VAULT_KEEP_IN_MEMORY_MS = 10_000L

/**
 * The vault as autofill sees it: the items it may suggest and what it
 * needs to match them, or [Locked].
 */
sealed interface AutofillVault {
    class Open(
        /**
         * The items of the visible profiles, without the deleted
         * and archived ones.
         */
        val ciphers: List<DSecret>,
        val getCiphers: GetCiphers,
        val getSuggestions: GetSuggestions<DSecret>,
        val equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
        val urlBlocks: VaultUrlBlocks,
    ) : AutofillVault {
        /**
         * The [ciphers] that match the [target], best first, at
         * most [SUGGESTIONS_MAX_COUNT] of them.
         */
        suspend fun suggestions(
            target: AutofillTarget,
            candidates: List<DSecret> = ciphers,
        ): List<DSecret> = getSuggestions(
            candidates,
            Getter { it },
            target,
            equivalentDomainsBuilderFactory,
        ).bind().take(SUGGESTIONS_MAX_COUNT)
    }

    data object Locked : AutofillVault
}

/**
 * The vault as autofill sees it. Emits [AutofillVault.Locked] while the
 * vault is locked, and a new [AutofillVault.Open] every time its items
 * change. The flow is cold: [sharedAutofillVaultFlow] keeps the items in memory.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun GetVaultSession.autofillVaultFlow(): Flow<AutofillVault> = invoke()
    .distinctUntilChanged()
    .flatMapLatest { session ->
        when (session) {
            is MasterSession.Key -> autofillVaultOpenFlow(session)

            is MasterSession.Empty -> {
                val v = AutofillVault.Locked
                flowOf(v)
            }
        }
    }
    .flowOn(Dispatchers.Default)

/**
 * The [autofillVaultFlow], shared in the [scope]. Keeps the items in memory
 * for [AUTOFILL_VAULT_KEEP_IN_MEMORY_MS] after the last subscriber leaves,
 * then forgets them: the vault may lock in between, and its items must never
 * replay to a later subscriber.
 */
fun GetVaultSession.sharedAutofillVaultFlow(
    scope: CoroutineScope,
): SharedFlow<AutofillVault> = autofillVaultFlow()
    .shareIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(
            stopTimeoutMillis = AUTOFILL_VAULT_KEEP_IN_MEMORY_MS,
            replayExpirationMillis = 0L,
        ),
        replay = 1,
    )

/** Everything a single unlocked session contributes to [AutofillVault.Open]. */
private class AutofillVaultOpenServices(
    val getCiphers: GetCiphers,
    val getProfiles: GetProfiles,
    val getSuggestions: GetSuggestions<DSecret>,
    val equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
    val urlBlocks: VaultUrlBlocks,
)

internal fun autofillVaultOpenFlow(
    session: MasterSession.Key,
): Flow<AutofillVault.Open> {
    val services = session.session.resolve {
        AutofillVaultOpenServices(
            getCiphers = get<GetCiphers>(),
            getProfiles = get<GetProfiles>(),
            getSuggestions = GetCipherSuggestions(get<GetSuggestions<Any?>>()),
            equivalentDomainsBuilderFactory = get<EquivalentDomainsBuilderFactory>(),
            urlBlocks = VaultUrlBlocks(
                getUrlBlocks = get<GetUrlBlocks>(),
                equivalentDomainsBuilderFactory = get<EquivalentDomainsBuilderFactory>(),
            ),
        )
    } ?: return emptyFlow()

    val ciphersRawFlow = filterHiddenProfiles(
        getProfiles = services.getProfiles,
        getCiphers = services.getCiphers,
        filter = null,
    )
    val ciphersFlow = ciphersRawFlow
        .map { ciphers ->
            val filteredCiphers = ciphers
                .filter { !it.deleted && !it.archived }
            filteredCiphers
        }
    return ciphersFlow
        .map { ciphers ->
            AutofillVault.Open(
                ciphers = ciphers,
                getCiphers = services.getCiphers,
                getSuggestions = services.getSuggestions,
                equivalentDomainsBuilderFactory = services.equivalentDomainsBuilderFactory,
                urlBlocks = services.urlBlocks,
            )
        }
}

private class GetCipherSuggestions(
    private val parent: GetSuggestions<Any?>,
) : GetSuggestions<DSecret> {
    override fun invoke(
        ciphers: List<DSecret>,
        getter: Getter<DSecret, DSecret>,
        target: AutofillTarget,
        equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
    ): IO<List<DSecret>> = parent
        .invoke(
            ciphers,
            Getter { it as DSecret },
            target,
            equivalentDomainsBuilderFactory,
        ) as IO<List<DSecret>>
}

/**
 * The values of the item to fill into the fields with the [hints], read
 * from the vault now. A one-time code is generated now too. Returns `null`
 * if the vault no longer has the item.
 */
suspend fun loadAutofillFields(
    accountId: String,
    cipherId: String,
    hints: Set<AutofillHint>,
    getCiphers: GetCiphers,
    getTotpCode: GetTotpCode,
): Map<AutofillHint, String>? {
    val cipher = getCiphers().first()
        .firstOrNull { it.accountId == accountId && it.id == cipherId }
        ?: return null
    return cipher.gett(
        hints = hints,
        getTotpCode = getTotpCode,
    ).bind()
}
