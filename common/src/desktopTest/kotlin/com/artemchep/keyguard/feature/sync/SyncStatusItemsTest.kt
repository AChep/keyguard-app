package com.artemchep.keyguard.feature.sync

import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SyncStatusItemsTest {
    @Test
    fun `app update row offers the update only with a link`() {
        var clicks = 0
        val linked = SyncStatusState.Issue(
            key = "app_update",
            kind = SyncStatusState.Issue.Kind.APP_UPDATE,
            problem = false,
            version = "3.8.2",
            onClick = { clicks += 1 },
        )
        withScene({ SyncStatusIssueItem(issue = linked, shapeState = 0) }) {
            nodeWithText("Update available")
            nodeWithText("Keyguard 3.8.2")
            clickText("Update")
        }
        assertEquals(1, clicks)

        val unlinked = linked.copy(onClick = null)
        withScene({ SyncStatusIssueItem(issue = unlinked, shapeState = 0) }) {
            nodeWithText("Keyguard 3.8.2")
            assertNull(nodeWithTextOrNull("Update"))
        }
    }
}
