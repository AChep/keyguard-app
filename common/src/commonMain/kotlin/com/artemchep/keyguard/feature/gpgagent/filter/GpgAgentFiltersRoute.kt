package com.artemchep.keyguard.feature.gpgagent.filter

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.agent.filter.KeyAgentFiltersScreen
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.protocol_gpg

object GpgAgentFiltersRoute : Route {
    @Composable
    override fun Content() {
        KeyAgentFiltersScreen(
            protocol = Res.string.protocol_gpg,
            state = produceGpgAgentFiltersState(),
        )
    }
}
