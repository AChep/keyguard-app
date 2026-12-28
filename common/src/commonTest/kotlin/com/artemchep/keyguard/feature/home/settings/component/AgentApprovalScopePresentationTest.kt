package com.artemchep.keyguard.feature.home.settings.component

import com.artemchep.keyguard.common.service.agent.AgentApprovalCachePolicy
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.pref_item_agent_approval_scope_table_shared
import com.artemchep.keyguard.res.pref_item_agent_approval_scope_windows_application_note
import com.artemchep.keyguard.res.pref_item_agent_approval_scope_windows_application_reuse
import com.artemchep.keyguard.res.pref_item_agent_approval_scope_windows_process_note
import com.artemchep.keyguard.res.pref_item_agent_approval_scope_windows_process_reuse
import kotlin.test.Test
import kotlin.test.assertEquals

class AgentApprovalScopePresentationTest {
    @Test
    fun `Windows SSH hides terminal isolation and describes available scopes`() {
        val presentation = agentApprovalScopePresentation(AgentApprovalScopePresentationPlatform.WindowsSsh)
        assertEquals(
            listOf(
                AgentApprovalCachePolicy.Connection,
                AgentApprovalCachePolicy.Process,
                AgentApprovalCachePolicy.Application,
            ),
            presentation.rows.map { it.policy },
        )
        assertEquals(null, presentation.row(AgentApprovalCachePolicy.Connection).noteResource)
        val process = presentation.row(AgentApprovalCachePolicy.Process)
        assertEquals(Res.string.pref_item_agent_approval_scope_windows_process_reuse, process.reuseBoundaryResource)
        assertEquals(Res.string.pref_item_agent_approval_scope_windows_process_note, process.noteResource)
        val app = presentation.row(AgentApprovalCachePolicy.Application)
        assertEquals(Res.string.pref_item_agent_approval_scope_windows_application_reuse, app.reuseBoundaryResource)
        assertEquals(Res.string.pref_item_agent_approval_scope_windows_application_note, app.noteResource)
        assertEquals(app, presentation.row(AgentApprovalCachePolicy.ApplicationAndTerminalSession))
        assertEquals(app, presentation.row(AgentApprovalCachePolicy.Default))
        assertEquals(listOf(app), presentation.rows.filter { it.isDefault })
        assertEquals(Res.string.pref_item_agent_approval_scope_table_shared, app.sameTerminalResource)
        assertEquals(Res.string.pref_item_agent_approval_scope_table_shared, app.otherTerminalResource)
        // Other platforms show every scope.
        val native = agentApprovalScopePresentation(AgentApprovalScopePresentationPlatform.Native)
        assertEquals(AgentApprovalCachePolicy.entries, native.rows.map { it.policy })
    }
}
