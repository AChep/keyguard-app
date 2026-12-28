package com.artemchep.keyguard.feature.home.vault.apple

import com.artemchep.keyguard.feature.home.vault.search.benchmark.BenchmarkCorpusSize
import com.artemchep.keyguard.feature.home.vault.search.benchmark.VaultSearchBenchmarkFixtures
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(FlowPreview::class)
class AppleFilterPerfReproTest {
    private fun big(itemCount: Int): VaultListFixtures {
        val corpus = VaultSearchBenchmarkFixtures.buildCorpora()
            .getValue(BenchmarkCorpusSize.Medium)
        return VaultListFixtures.of(
            ciphers = corpus.items.take(itemCount),
            metadata = corpus.metadata,
        )
    }

    @Test
    fun steadyStateTogglesDoNotBurstEmissions() {
        val fixtures = big(617)
        val harness = VaultListTestHarness(fixtures)
        harness.runDual(screenName = "apple_perf_repro") {
            var emissions = 0
            apple.source.filterState
                .onEach { emissions += 1 }
                .launchIn(scope.screenScope)

            // Settle the catalog + initial filter state.
            val catalog = withTimeout(20.seconds) {
                apple.source.filterCatalog.first { it.groups.isNotEmpty() }
            }
            // Out-wait the universe's startup settling (an equal-content
            // re-emission of the cipher list).
            withTimeout(20.seconds) {
                apple.source.filterState.debounce(200.milliseconds).first { it.enabledIds.isNotEmpty() }
            }

            val target = catalog.groups
                .first { it.sectionId == "type" }
                .items.first().id

            val perToggleEmissions = ArrayList<Int>()

            for (wantChecked in listOf(true, false)) {
                val before = emissions
                apple.source.invokeFilter(target)
                // Allow any trailing duplicate a beat to arrive so we count it.
                withTimeout(20.seconds) {
                    apple.source.filterState.debounce(80.milliseconds)
                        .first { fs -> (target in fs.checkedIds) == wantChecked }
                }
                perToggleEmissions += emissions - before
            }

            assertTrue(
                perToggleEmissions.all { it <= 3 },
                "each toggle must emit filterState at most three times; got $perToggleEmissions",
            )
        }
    }
}
