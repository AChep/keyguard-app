package com.artemchep.keyguard.feature.agent.filter

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.agent_filters_title
import com.artemchep.keyguard.res.items_n
import com.artemchep.keyguard.res.protocol_gpg
import com.artemchep.keyguard.res.protocol_ssh
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.mouseClick
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.withScene
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KeyAgentFiltersScreenTest {
    @Test
    fun bothProtocolsShowTheTitleWhileLoadingAndSaveTheCurrentDraft() = runBlocking {
        val count = getString(Res.string.items_n, "2")
        for (protocol in listOf(Res.string.protocol_ssh, Res.string.protocol_gpg)) {
            val title = getString(Res.string.agent_filters_title, getString(protocol))
            val state = mutableStateOf<Loadable<KeyAgentFiltersState>>(Loadable.Loading)
            val actions = mutableListOf<String>()
            withScene(content = { KeyAgentFiltersScreen(protocol, state.value) }) {
                nodeWithText(title)
                assertEquals(0, buttons().size)
                assertNull(nodeWithTextOrNull(count))

                state.value = Loadable.Ok(
                    KeyAgentFiltersState(
                        count = 1,
                        onSave = { actions += "old save" },
                        onReset = { actions += "reset" },
                    ),
                )
                advanceTimeBy(500)
                mouseClick(buttons().first().boundsInRoot.center)
                assertEquals(listOf("reset"), actions)

                state.value = Loadable.Ok(KeyAgentFiltersState(count = 2, onSave = { actions += "save" }))
                advanceTimeBy(500)
                nodeWithText(title)
                nodeWithText(count)
                val (reset, save) = buttons()
                mouseClick(reset.boundsInRoot.center)
                mouseClick(save.boundsInRoot.center)
                assertEquals(listOf("reset", "save"), actions)
            }
        }
    }

    // With no navigation stack or filter rows the only buttons are Reset above Save.
    private fun ImageComposeScene.buttons() = mergedNodes()
        .filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
        .sortedBy { it.boundsInRoot.top }
}
