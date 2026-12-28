package com.artemchep.keyguard.feature.home.vault.apple

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.feature.home.vault.model.FilterItem
import com.artemchep.keyguard.feature.home.vault.screen.FilterSection
import com.artemchep.keyguard.feature.home.vault.search.benchmark.BenchmarkCorpusSize
import com.artemchep.keyguard.feature.home.vault.search.benchmark.VaultSearchBenchmarkFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A private native vault's one collection is hidden: the vault filters offer no entry for it,
 * and its items match "No collection", as a personal Bitwarden item does.
 */
class VaultListHiddenCollectionTest {
    private val corpus = VaultSearchBenchmarkFixtures.buildCorpora()
        .getValue(BenchmarkCorpusSize.Small)

    private val hidden = DCollection(
        id = "private-collection",
        externalId = null,
        organizationId = null,
        accountId = "account-personal",
        revisionDate = Instant.fromEpochSeconds(0),
        name = "",
        readOnly = false,
        hidePasswords = false,
        hidden = true,
    )

    private val inWork = corpus.items[0].copy(
        organizationId = "org-engineering",
        collectionIds = setOf("collection-work"),
    )
    private val personal = corpus.items[1].copy(
        organizationId = null,
        collectionIds = emptySet(),
    )
    private val private1 = corpus.items[2].copy(
        accountId = hidden.accountId,
        organizationId = null,
        collectionIds = setOf(hidden.id),
    )
    private val private2 = corpus.items[3].copy(
        accountId = hidden.accountId,
        organizationId = null,
        collectionIds = setOf(hidden.id),
    )

    private val fixtures = VaultListFixtures.of(
        ciphers = listOf(inWork, personal, private1, private2),
        metadata = corpus.metadata.copy(
            collections = corpus.metadata.collections + hidden,
        ),
    )

    private val FilterItem.ChipItem.collectionFilters
        get() = (filter as? FilterItem.Item.Filter.Toggle)
            ?.filters
            ?.filterIsInstance<DFilter.ById>()
            .orEmpty()

    @Test
    fun `the hidden collection has no filter entry and its items match no collection`() {
        VaultListTestHarness(fixtures).run {
            awaitItems { it.cipherItems().size == fixtures.ciphers.size }

            val chips = awaitState(description = "the collection filters") { state ->
                state.filterChips(FilterSection.COLLECTION.id).isNotEmpty()
            }.filterChips(FilterSection.COLLECTION.id)
            val ids = chips.flatMap { chip -> chip.collectionFilters.map { it.id } }
            assertEquals(listOf("collection-work", null), ids)
            assertTrue(chips.none { it.title.isEmpty() }, chips.map { it.title }.toString())

            val isNoCollection = { chip: FilterItem.ChipItem ->
                chip.collectionFilters.any { it.id == null }
            }
            toggleFilterChip(FilterSection.COLLECTION.id, predicate = isNoCollection)
            val expectedIds = setOf(personal.id, private1.id, private2.id)
            awaitItems(description = "the items in no collection that shows") { items ->
                items.cipherIds().toSet() == expectedIds
            }
        }
    }
}
