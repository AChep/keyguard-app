package com.artemchep.keyguard.feature.agent.filter

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GpgAgentFilter
import com.artemchep.keyguard.common.model.KeyAgentFilter
import com.artemchep.keyguard.common.model.SshAgentFilter
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.model.testCipherFilterContext
import com.artemchep.keyguard.common.service.gpgagent.impl.GpgAgentRequestTestFixture
import com.artemchep.keyguard.common.usecase.GetGpgAgentFilter
import com.artemchep.keyguard.common.usecase.GetSshAgentFilter
import com.artemchep.keyguard.common.usecase.PutGpgAgentFilter
import com.artemchep.keyguard.common.usecase.PutSshAgentFilter
import com.artemchep.keyguard.feature.gpgagent.filter.gpgAgentFiltersStateProducer
import com.artemchep.keyguard.feature.home.vault.apple.InMemoryScreenStateStore
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.apple.RecordingNavigationController
import com.artemchep.keyguard.feature.home.vault.apple.RecordingShowMessage
import com.artemchep.keyguard.feature.home.vault.apple.VaultListFixtureFlows
import com.artemchep.keyguard.feature.home.vault.apple.VaultListFixtures
import com.artemchep.keyguard.feature.home.vault.apple.newVaultListTestScope
import com.artemchep.keyguard.feature.home.vault.apple.vaultListTestKoin
import com.artemchep.keyguard.feature.home.vault.search.engine.VaultSearchIndexMetadata
import com.artemchep.keyguard.feature.home.vault.search.filter.FilterHolder
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.sshagent.filter.sshAgentFiltersStateProducer
import com.artemchep.keyguard.platform.get
import com.artemchep.keyguard.platform.leBundleOf
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class KeyAgentFilterDraftTest {
    private enum class Agent { SSH, GPG }

    private val account = mapOf("account" to setOf(DFilter.ById("a", DFilter.ById.What.ACCOUNT)))
    private val empty = mapOf("empty" to emptySet<DFilter.Primitive>())
    private val saved = account + empty
    private val other = mapOf("account" to setOf(DFilter.ById("b", DFilter.ById.What.ACCOUNT)))

    private val ssh = createSecret(
        id = "ssh",
        type = DSecret.Type.SshKey,
        sshKey = DSecret.SshKey(privateKey = "test", publicKey = "ssh-ed25519 test"),
    )
    private val gpg = GpgAgentRequestTestFixture.createGpgCipher("A".repeat(40))
    private val ciphers = listOf(ssh, gpg).flatMap { key ->
        listOf(
            key.copy(accountId = "a"),
            key.copy(accountId = "b", id = key.id + "-b"),
            key.copy(accountId = "b", id = key.id + "-archived", archivedDate = TEST_INSTANT),
        )
    } + createSecret("login", accountId = "a")
    private val fixtures = VaultListFixtureFlows(VaultListFixtures.of(ciphers, VaultSearchIndexMetadata()))

    @Test
    fun restoredDraftOverridesSavedSettingsAndActionsUseNormalizedSelections() = runTest {
        data class Case(
            val draft: FilterHolder?,
            val count: Int,
            val canSave: Boolean,
            val canReset: Boolean,
        )
        val cases = listOf(
            Case(null, 1, canSave = false, canReset = true),
            Case(FilterHolder(saved), 1, canSave = false, canReset = true),
            Case(FilterHolder(other + empty), 1, canSave = true, canReset = true),
            Case(FilterHolder(emptyMap()), 2, canSave = true, canReset = false),
            Case(FilterHolder(empty), 2, canSave = true, canReset = false),
        )
        for (agent in Agent.entries) {
            for (case in cases) {
                val navigation = RecordingNavigationController(backgroundScope)
                val key = "$agent:pending_filter"
                val bundle = case.draft?.let { leBundleOf(key to Json.encodeToString(it)) } ?: leBundleOf()
                val scope = newVaultListTestScope(
                    screenName = agent.name,
                    screenScope = backgroundScope,
                    appScope = backgroundScope,
                    screenStateStore = InMemoryScreenStateStore(),
                    navigationController = navigation,
                    showMessage = RecordingShowMessage(),
                    clipboardService = RecordingClipboardService(),
                    bundle = bundle,
                )
                val written = CompletableDeferred<KeyAgentFilter>()
                val states = scope.editor(agent, written)
                val state = states.first()
                val label = "$agent $case"
                assertEquals(case.count, state.count, label)
                assertEquals(case.canSave, state.onSave != null, label)
                assertEquals(case.canReset, state.onReset != null, label)
                val expected = case.draft ?: FilterHolder(account)
                assertEquals(Json.encodeToString(expected), scope.persistedState()[key], label)
                val save = state.onSave ?: run {
                    assertNotNull(state.onReset).invoke()
                    states.first { it.count == 2 && it.onReset == null }.onSave
                }
                assertFalse(written.isCompleted)
                assertNotNull(save).invoke()
                assertEquals(if (case.canReset && case.canSave) other else emptyMap(), written.await().state, label)
                assertIs<NavigationIntent.PopById>(navigation.intents.single())
            }
        }
    }

    private suspend fun RememberStateFlowScope.editor(
        agent: Agent,
        written: CompletableDeferred<KeyAgentFilter>,
    ): Flow<KeyAgentFiltersState> {
        val di = vaultListTestKoin(fixtures)
        return when (agent) {
            Agent.SSH -> sshAgentFiltersStateProducer(
                filterContext = testCipherFilterContext(),
                getCipherFilters = di.get(),
                getSshAgentFilter = object : GetSshAgentFilter {
                    override fun invoke() = flowOf(SshAgentFilter(saved))
                },
                putSshAgentFilter = object : PutSshAgentFilter {
                    override fun invoke(p1: SshAgentFilter): IO<Unit> = { written.complete(p1) }
                },
                getCiphers = di.get(),
                getAccounts = di.get(),
                getProfiles = di.get(),
                getTags = di.get(),
                getFolders = di.get(),
                getCollections = di.get(),
                getOrganizations = di.get(),
            )

            Agent.GPG -> gpgAgentFiltersStateProducer(
                filterContext = testCipherFilterContext(),
                getCipherFilters = di.get(),
                getGpgAgentFilter = object : GetGpgAgentFilter {
                    override fun invoke() = flowOf(GpgAgentFilter(saved))
                },
                putGpgAgentFilter = object : PutGpgAgentFilter {
                    override fun invoke(p1: GpgAgentFilter): IO<Unit> = { written.complete(p1) }
                },
                getCiphers = di.get(),
                getAccounts = di.get(),
                getProfiles = di.get(),
                getTags = di.get(),
                getFolders = di.get(),
                getCollections = di.get(),
                getOrganizations = di.get(),
            )
        }.mapNotNull { it.getOrNull() }
    }
}
