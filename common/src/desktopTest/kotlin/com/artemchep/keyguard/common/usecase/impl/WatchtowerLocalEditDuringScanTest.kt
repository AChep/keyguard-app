package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomains
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.usecase.CipherUrlCheck
import com.artemchep.keyguard.common.usecase.CipherUrlDuplicateCheck
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.common.usecase.GetBreaches
import com.artemchep.keyguard.common.usecase.GetBreachesLatestDate
import com.artemchep.keyguard.common.usecase.GetCheckPwnedServices
import com.artemchep.keyguard.common.usecase.GetCipherSnapshots
import com.artemchep.keyguard.common.usecase.GetEquivalentDomains
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.entity.HibpBreachGroup
import com.artemchep.keyguard.provider.bitwarden.entity.HibpBreachResponse
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherBreachCheckImpl
import com.artemchep.keyguard.test.TestGetCheckPinPasswords
import com.artemchep.keyguard.test.withTempDirectory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WatchtowerLocalEditDuringScanTest {
    @Test
    fun `a local edit invalidates an in-flight per-item check`() = exerciseEdit(WatchtowerClientMode.CHANGED_ONLY)

    @Test
    fun `a local edit invalidates an in-flight whole-vault check`() = exerciseEdit(WatchtowerClientMode.ALL)

    @Test
    fun `website breach batches share one catalogue and refresh it on the next scan`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val breach = HibpBreachResponse(
            domain = "example.com",
            breachDate = LocalDate(2026, 2, 1),
            dataClasses = listOf("Passwords"),
        )
        var catalogueLoads = 0
        val processor = websiteBreachCheck(object : GetBreaches {
            override fun invoke(forceRefresh: Boolean) = ioEffect {
                catalogueLoads++
                HibpBreachGroup(listOf(breach))
            }
        })
        withTempDirectory("watchtower-website-batches") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 0)
                val uri = BitwardenCipher.Login.Uri(uri = "https://example.com")
                repeat(129) { index ->
                    val cipher = watchtowerLogin(index)
                    fixture.edit(cipher.copy(login = checkNotNull(cipher.login).copy(uris = listOf(uri))))
                }
                fixture.start(listOf(processor))
                fixture.awaitFirstWatchtowerWrite()
                advanceUntilIdle()

                assertEquals(129, fixture.database().watchtowerThreatQueries.getThreats().executeAsList().size)
                assertEquals(1, catalogueLoads)

                fixture.rename("login-0", "Edited website")
                advanceUntilIdle()
                assertEquals(2, catalogueLoads)
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun `duplicate URI checks only write results for applicable items`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val processor = WatchtowerDuplicateUris(
            getAutofillDefaultMatchDetection = object : GetAutofillDefaultMatchDetection {
                override fun invoke() = flowOf(DSecret.Uri.MatchType.Exact)
            },
            cipherUrlDuplicateCheck = object : CipherUrlDuplicateCheck {
                override fun invoke(
                    a: DSecret.Uri,
                    b: DSecret.Uri,
                    defaultMatchDetection: DSecret.Uri.MatchType,
                    equivalentDomains: EquivalentDomains,
                ) = io(a.takeIf { it.uri == b.uri })
            },
            equivalentDomainsBuilderFactory = EquivalentDomainsBuilderFactory(
                logRepository = LogRepositoryBridge(emptyList()),
                getEquivalentDomains = object : GetEquivalentDomains {
                    override fun invoke() = flowOf(emptyList<DEquivalentDomains>())
                },
            ),
        )
        withTempDirectory("watchtower-duplicate-uris") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 2)
                val item = watchtowerLogin(0)
                val login = requireNotNull(item.login)
                val uri = BitwardenCipher.Login.Uri(uri = "https://example.com")
                fixture.edit(item.copy(login = login.copy(uris = listOf(uri, uri))))
                fixture.start(listOf(processor))
                fixture.awaitFirstWatchtowerWrite()
                advanceUntilIdle()

                val queries = fixture.database().watchtowerThreatQueries
                val alert = queries.getThreats().executeAsOne()
                assertEquals(item.cipherId, alert.cipherId)
                assertEquals(WATCHTOWER_TEST_ACCOUNT.id, alert.accountId)
                assertEquals(2, fixture.writeStatements)

                fixture.edit(item.copy(login = login.copy(uris = listOf(uri))))
                advanceUntilIdle()

                assertTrue(queries.getThreats().executeAsList().isEmpty())
                assertEquals(3, fixture.writeStatements)
            } finally {
                fixture.close()
            }
        }
    }

    private fun exerciseEdit(scanMode: WatchtowerClientMode) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val started = CompletableDeferred<Unit>()
        val finishOldCheck = CompletableDeferred<Unit>()
        val newSnapshotReady = CompletableDeferred<Unit>()
        val publishNewSnapshot = CompletableDeferred<Unit>()
        val evaluatedNames = mutableListOf<String>()
        val processor = object : WatchtowerClientTyped {
            override val mode = scanMode
            override val type = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true)).type
            override fun version() = flowOf("1")

            override suspend fun process(ciphers: List<DSecret>): List<WatchtowerClientResult> {
                val editedItem = ciphers.first { it.id == "login-0" }
                evaluatedNames += editedItem.name
                if (started.complete(Unit)) finishOldCheck.await()
                return ciphers.map { cipher ->
                    val value = if (scanMode == WatchtowerClientMode.ALL) editedItem.name else cipher.name
                    WatchtowerClientResult(value = value, threat = true, cipher = cipher)
                }
            }
        }

        withTempDirectory("watchtower-local-edit") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            val snapshotSource = object : GetCipherSnapshots {
                override fun invoke() = fixture.snapshots().onEach { snapshots ->
                    if (snapshots.any { it.key.dataRevCounter > 0L }) {
                        newSnapshotReady.complete(Unit)
                        publishNewSnapshot.await()
                    }
                }
            }
            try {
                fixture.seed(logins = 2)
                val queries = fixture.database().watchtowerThreatQueries
                fixture.start(listOf(processor), snapshotSource)
                started.await()
                fixture.rename("login-0", "Edited item")
                newSnapshotReady.await()

                // Force the completed old check to reach the database while the new snapshot is still queued.
                finishOldCheck.complete(Unit)
                advanceUntilIdle()
                assertEquals(listOf("Cipher"), evaluatedNames)
                val beforeNewScan = queries.getThreats().executeAsList().map { it.cipherId }
                val expectedBeforeNewScan = if (scanMode == WatchtowerClientMode.ALL) emptyList() else listOf("login-1")
                assertEquals(expectedBeforeNewScan, beforeNewScan)

                publishNewSnapshot.complete(Unit)
                advanceUntilIdle()
                val reports = queries.getScanRows(listOf("login-0", "login-1"), listOf(processor.type)).executeAsList()
                    .associateBy { it.cipherId }
                assertEquals(listOf("Cipher", "Edited item"), evaluatedNames)
                assertEquals("Edited item", fixture.alertValue("login-0", processor.type))
                assertEquals(1L, reports.getValue("login-0").cipherDataRevCounter)
                val expectedPeerValue = if (scanMode == WatchtowerClientMode.ALL) "Edited item" else "Cipher"
                assertEquals(expectedPeerValue, fixture.alertValue("login-1", processor.type))
                assertEquals(0L, reports.getValue("login-1").cipherDataRevCounter)
            } finally {
                fixture.close()
            }
        }
    }
}

private fun websiteBreachCheck(getBreaches: GetBreaches): WatchtowerWebsitePwned {
    val domains = object : GetEquivalentDomains {
        override fun invoke() = flowOf(emptyList<DEquivalentDomains>())
    }
    return WatchtowerWebsitePwned(
        getAutofillDefaultMatchDetection = object : GetAutofillDefaultMatchDetection {
            override fun invoke() = flowOf(DSecret.Uri.MatchType.Exact)
        },
        cipherBreachCheck = CipherBreachCheckImpl(object : CipherUrlCheck {
            override fun invoke(
                uri: DSecret.Uri,
                url: String,
                defaultMatchDetection: DSecret.Uri.MatchType,
                equivalentDomains: EquivalentDomains,
            ) = io(uri.uri == "https://$url")
        }),
        equivalentDomainsBuilderFactory = EquivalentDomainsBuilderFactory(LogRepositoryBridge(emptyList()), domains),
        getBreaches = getBreaches,
        getBreachesLatestDate = object : GetBreachesLatestDate {
            override fun invoke() = flowOf(null)
        },
        getEquivalentDomains = domains,
        getCheckPwnedServices = object : GetCheckPwnedServices {
            override fun invoke() = flowOf(true)
        },
    )
}
