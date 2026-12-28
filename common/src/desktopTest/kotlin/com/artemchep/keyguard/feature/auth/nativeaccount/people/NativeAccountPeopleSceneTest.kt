@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.people

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeAccountPeopleSceneTest {
    @Test
    fun `a long shared name keeps both guests' identifying suffixes visible`() {
        fun guest(id: String) = NativeAccountPeopleState.Person(
            id = id,
            name = "Alexandra Taylor Morgan Jordan Avery Cameron Parker Reed · $id",
            initials = "AT",
            accentSeed = id,
            badge = null,
            text = null,
            dropdown = persistentListOf(),
            devices = persistentListOf(),
        )
        val guests = persistentListOf(guest("12345678"), guest("87654321"))
        val state = NativeAccountPeopleState.Empty.copy(people = guests)
        withScene({
            Box(Modifier.width(320.dp)) {
                NativeAccountPeopleContent(Loadable.Ok(state))
            }
        }) {
            guests.forEach { assertWhole(textNode(it.name)) }
        }
    }

    @Test
    fun `the first invitation stays visible but disabled during a change`() {
        var invitations = 0
        var busy by mutableStateOf(true)
        val state = NativeAccountPeopleState.Empty.copy(onInvite = { invitations++ })
        withScene({
            NativeAccountPeopleContent(Loadable.Ok(state.copy(busy = busy)))
        }) {
            val label = "Invite a person"
            assertTrue(SemanticsProperties.Disabled in nodeWithText(label).config)
            busy = false
            draw()
            clickText(label)
            assertEquals(1, invitations)
        }
    }
}
