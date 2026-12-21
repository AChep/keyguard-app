package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.io.shared
import com.artemchep.keyguard.common.io.toIO
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.logging.postDebug
import com.artemchep.keyguard.common.usecase.GetEquivalentDomains
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class EquivalentDomains(
    val domains: Map<String, List<String>>,
) {
    fun findEqDomains(domain: String): List<String> {
        val domainLowerCase = domain.lowercase()
        return domains[domainLowerCase] ?: listOf(domain)
    }
}

class EquivalentDomainsBuilderFactory(
    private val logRepository: LogRepository,
    private val getEquivalentDomains: GetEquivalentDomains,
) {
    companion object {
        private const val TAG = "EqDomainsFactory"
    }

    /** Keep one snapshot for a single browser operation. Approval starts a fresh operation. */
    internal fun forRequest() = EquivalentDomainsBuilderFactory(logRepository, getEquivalentDomains)

    private val ref = atomic<EquivalentDomainsBuilder?>(null)
    private val refLock = SynchronizedObject()

    fun build(
    ): EquivalentDomainsBuilder {
        val existingBuilder = ref.value
        if (existingBuilder != null) {
            logRepository.postDebug(TAG) {
                "Reused exiting equivalent domains builder!"
            }
            return existingBuilder
        }

        return synchronized(refLock) {
            val existingBuilder2 = ref.value
            if (existingBuilder2 != null) {
                logRepository.postDebug(TAG) {
                    "Reused exiting equivalent domains builder!"
                }
                return@synchronized existingBuilder2
            }

            logRepository.postDebug(TAG) {
                "Created a new equivalent domains builder!"
            }

            val builder = createNewEquivalentDomainsBuilder()
            ref.value = builder
            builder
        }
    }

    private fun createNewEquivalentDomainsBuilder(
    ): EquivalentDomainsBuilder {
        val sharedAllEquivalentDomains = getEquivalentDomains()
            .toIO()
            .shared("AllEquivalentDomains")
        return EquivalentDomainsBuilder(
            logRepository = logRepository,
            sharedAllEquivalentDomains = sharedAllEquivalentDomains,
        )
    }
}

class EquivalentDomainsBuilder(
    private val logRepository: LogRepository,
    private val sharedAllEquivalentDomains: IO<List<DEquivalentDomains>>,
) {
    companion object {
        private const val TAG = "EqDomainsBuilder"
    }

    private val mutex = Mutex()

    private var state = persistentMapOf<String, IO<EquivalentDomains>>()

    private val allAccounts = sharedAllEquivalentDomains
        .effectMap { allEquivalentDomains ->
            logRepository.postDebug(TAG) {
                "Building optimized equivalent domains for all accounts."
            }
            equivalentDomainsOfAllAccounts(allEquivalentDomains)
        }
        .shared("AllAccountsEquivalentDomains")

    /**
     * The equivalent domains of all the accounts at once, see [equivalentDomainsOfAllAccounts]:
     * for a check that belongs to no account, such as whether to offer to save a login.
     */
    suspend fun getAndCacheAll(): EquivalentDomains = allAccounts.bind()

    suspend fun getAndCache(
        accountId: String,
    ): EquivalentDomains {
        // Fast path:
        // the corresponding task already exists
        val existingTask = state[accountId]
        if (existingTask != null) {
            return existingTask
                .bind()
        }

        return mutex.withLock {
            val existingTaskV2 = state[accountId]
            if (existingTaskV2 != null) {
                return@withLock existingTaskV2
            }

            logRepository.postDebug(TAG) {
                "Building optimized equivalent domains for '$accountId' account."
            }

            val task = sharedAllEquivalentDomains
                .effectMap { allEquivalentDomains ->
                    val equivalentDomains = allEquivalentDomains
                        .asSequence()
                        .filter { !it.excluded && it.accountId == accountId }
                        .flatMap { entry ->
                            val list = entry.domains
                            list
                                .asSequence()
                                .map { d ->
                                    d to list
                                }
                        }
                        .toMap()
                    EquivalentDomains(
                        domains = equivalentDomains,
                    )
                }
                .shared("AccountEquivalentDomains")

            state = state.put(accountId, task)
            task
        }.bind()
    }
}

/**
 * The equivalent domains of all the accounts in one: a domain is equivalent to every domain
 * that a group of any account lists with it. The excluded groups are left out.
 */
fun equivalentDomainsOfAllAccounts(
    groups: Collection<DEquivalentDomains>,
): EquivalentDomains {
    val domains = mutableMapOf<String, MutableSet<String>>()
    groups
        .filter { !it.excluded }
        .forEach { group ->
            group.domains.forEach { domain ->
                domains.getOrPut(domain) { linkedSetOf() } += group.domains
            }
        }
    return EquivalentDomains(
        domains = domains.mapValues { (_, equivalents) -> equivalents.toList() },
    )
}
