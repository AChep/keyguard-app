package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.feature.navigation.NavigationEntryConfig
import com.artemchep.keyguard.feature.navigation.NavigationPileState
import com.artemchep.keyguard.feature.navigation.NavigationReduction
import com.artemchep.keyguard.feature.navigation.NavigationStackState
import com.artemchep.keyguard.feature.navigation.reduce
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ItemReceiveRouteTest {
    @Test
    fun restoringAnEntryCannotCreateANewInvitation() {
        val route = ItemReceiveRoute("original")
        val detach = route.attach()
        assertTrue(route.claimInvitation("original"))
        detach()
        route.attach()
        assertFalse(route.claimInvitation("original"))
        val delayed = ItemReceiveRoute("original")
        delayed.attach().invoke()
        assertFalse(delayed.claimInvitation("original"))
    }

    @Test
    fun lockBeforeTheFirstFrameInvalidatesTheUnclaimedInvitation() {
        val route = ItemReceiveRoute("original")
        route.attach().invoke()
        route.attach()
        assertFalse(route.claimInvitation("after-unlock"))
        assertFalse(route.claimInvitation(null))
    }

    @Test
    fun replacingOrOverlappingPanesKeepsTheSameOwnerUntilTheLastOneLeaves() = runTest {
        val route = ItemReceiveRoute("original")
        val first = route.attach()
        var hidden = 0
        backgroundScope.launch { route.onHidden { hidden++ } }
        testScheduler.runCurrent()
        val second = route.attach()
        first()
        testScheduler.runCurrent()
        assertEquals(0, hidden)
        second()
        val third = route.attach()
        testScheduler.runCurrent()
        assertEquals(0, hidden)
        third()
        testScheduler.runCurrent()
        assertEquals(1, hidden)
    }

    @Test
    fun repeatedCancelOrRetryCannotPopTheParentOrReplaceANewInvitation() {
        val route = ItemReceiveRoute("original")
        val entries = persistentListOf(
            NavigationEntryConfig("root", ItemReceiveRoute("original")),
            NavigationEntryConfig("receive", route),
        )
        val pile = NavigationPileState(persistentListOf(NavigationStackState("vault", entries)))
        for (retry in listOf(false, true)) {
            val exit = route.receiveExit("receive", retry)
            val result = assertIs<NavigationReduction.Handled>(pile.reduce("vault", exit) { "next" })
            val after = result.pile.stacks.single().entries
            assertEquals(if (retry) listOf("root", "next") else listOf("root"), after.map { it.id })
            assertEquals(NavigationReduction.Unhandled, result.pile.reduce("vault", exit) { error("Stale retry") })
        }
    }
}
