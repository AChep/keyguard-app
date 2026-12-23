package com.artemchep.keyguard.feature.sshagent.filter

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.agent.filter.KeyAgentFiltersScreen
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.protocol_ssh

object SshAgentFiltersRoute : Route {
    @Composable
    override fun Content() {
        KeyAgentFiltersScreen(
            protocol = Res.string.protocol_ssh,
            state = produceSshAgentFiltersState(),
        )
    }
}
