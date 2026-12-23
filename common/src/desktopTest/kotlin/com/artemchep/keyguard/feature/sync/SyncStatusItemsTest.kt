@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.feature.sync

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncStatusItemsTest {
    @Test
    fun `long recovery action wraps below the message on phones and stays inline when it fits`() {
        val message = "This certificate is no longer available on this device. Choose it again."
        val action = "Replace certificate"
        var clicks = 0
        val issue = SyncStatusState.Issue(
            key = "sync_failed:account",
            kind = SyncStatusState.Issue.Kind.SYNC_FAILED,
            problem = true,
            accountTitle = "Personal",
            cause = SyncFailureCause.CERTIFICATE_MISSING,
            recovery = SyncRecovery.REPLACE_CERTIFICATE,
            onClick = { clicks++ },
        )
        fun checkLayout(width: Int, fontScale: Float, stacked: Boolean) {
            withScene({
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    Box {
                        SyncStatusIssueItem(issue, shapeState = 0, modifier = Modifier.width(width.dp))
                    }
                }
            }) {
                val description = semanticsOwners
                    .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                    .single { message in it.texts() }
                    .boundsInRoot
                val button = nodeWithText(action).boundsInRoot
                if (stacked) {
                    assertTrue(description.width > width / 2)
                    assertTrue(button.top >= description.bottom)
                } else {
                    assertTrue(button.left >= description.right)
                    assertTrue(button.top < description.bottom)
                }
                clickText(action)
            }
        }
        checkLayout(width = 412, fontScale = 1f, stacked = true)
        checkLayout(width = 320, fontScale = 1.5f, stacked = true)
        checkLayout(width = 860, fontScale = 1f, stacked = false)
        assertEquals(3, clicks)
    }

    @Test
    fun `credential failure shows a compact review action on phones`() {
        var clicks = 0
        val issue = SyncStatusState.Issue(
            key = "sync_failed:account",
            kind = SyncStatusState.Issue.Kind.SYNC_FAILED,
            problem = true,
            accountTitle = "Personal",
            cause = SyncFailureCause.DATABASE_CREDENTIALS,
            recovery = SyncRecovery.UPDATE_DATABASE_CREDENTIALS,
            onClick = { clicks++ },
        )
        withScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                Box {
                    SyncStatusIssueItem(issue, shapeState = 0, modifier = Modifier.width(412.dp))
                }
            }
        }) {
            val message = semanticsOwners
                .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .single { "Wrong password or key file" in it.texts() }
                .boundsInRoot
            val button = nodeWithText("Review").boundsInRoot
            assertTrue(button.left >= message.right)
            assertTrue(button.top < message.bottom)
            assertNull(nodeWithTextOrNull("Update database credentials"))
            clickText("Review")
        }
        assertEquals(1, clicks)
    }

    @Test
    fun `database access has a dedicated action while other sync errors still retry`() {
        var clicks = 0
        val issue = SyncStatusState.Issue(
            key = "sync_failed:account",
            kind = SyncStatusState.Issue.Kind.SYNC_FAILED,
            problem = true,
            accountTitle = "Vault.kdbx",
            recovery = SyncRecovery.RESTORE_DATABASE_ACCESS,
            onClick = { clicks++ },
        )
        withScene({ SyncStatusIssueItem(issue = issue, shapeState = 0) }) {
            assertNull(nodeWithTextOrNull("Retry"))
            clickText("Restore access")
        }
        val generic = issue.copy(recovery = SyncRecovery.RETRY)
        withScene({ SyncStatusIssueItem(issue = generic, shapeState = 0) }) {
            assertNull(nodeWithTextOrNull("Restore access"))
            clickText("Retry")
        }
        val expired = issue.copy(recovery = SyncRecovery.SIGN_IN)
        withScene({ SyncStatusIssueItem(issue = expired, shapeState = 0) }) {
            assertNull(nodeWithTextOrNull("Retry"))
            assertNull(nodeWithTextOrNull("Restore access"))
            nodeWithText("Sign in again to resume syncing.")
            clickText("Sign in")
        }
        val sends = issue.copy(kind = SyncStatusState.Issue.Kind.FAILED_SENDS, count = 2)
        withScene({ SyncStatusIssueItem(issue = sends, shapeState = 0) }) {
            nodeWithText("2 Sends failed to sync")
            clickText("Review")
        }
        withScene({ SyncStatusIssueItem(issue = sends.copy(count = 1), shapeState = 0) }) {
            nodeWithText("1 Send failed to sync")
        }
        assertEquals(4, clicks)
    }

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
