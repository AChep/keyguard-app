@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.ui.wizard

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.use
import com.artemchep.keyguard.common.service.backup.BackupDestinationReview
import com.artemchep.keyguard.common.service.backup.BackupRetention
import com.artemchep.keyguard.feature.agent.help.AgentAutomaticSetupContent
import com.artemchep.keyguard.feature.agent.help.AgentSetupConflict
import com.artemchep.keyguard.feature.agent.help.AgentSetupOperation
import com.artemchep.keyguard.feature.agent.help.AgentSetupStep
import com.artemchep.keyguard.feature.agent.help.SetupAgent
import com.artemchep.keyguard.feature.agent.help.agentSetupPreviewData
import com.artemchep.keyguard.feature.agent.help.agentSetupPreviewState
import com.artemchep.keyguard.feature.export.ExportPasswordMismatchPreview
import com.artemchep.keyguard.feature.export.ExportReviewPreview
import com.artemchep.keyguard.feature.home.settings.backups.AutomaticBackupsPreviewData
import com.artemchep.keyguard.feature.home.settings.backups.AutomaticBackupsSetupContent
import com.artemchep.keyguard.feature.home.settings.backups.BackupSetupReviewPreview
import com.artemchep.keyguard.feature.home.settings.backups.BackupSetupStep
import com.artemchep.keyguard.feature.home.settings.backups.automaticBackupsSetupPreviewState
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.draw
import com.artemchep.keyguard.ui.focusedNode
import com.artemchep.keyguard.ui.keyboardScene
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithDescription
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.settle
import com.artemchep.keyguard.ui.textLayout
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.texts
import kotlinx.collections.immutable.persistentListOf
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class WizardSummarySceneTest {
    @Test
    fun reviewLabelsAndValuesShareABaselineInSeparateColumns() {
        for (width in listOf(320, 360, 1280)) {
            for (direction in LayoutDirection.entries) {
                wizardScene(width, 800, 1f, direction, content = { ExportReviewPreview() }) {
                    assertSummaryColumns("Format", "Bitwarden compatibility", direction)
                    val compatibility = nodeWithText("Bitwarden compatibility")
                    assertEquals(listOf("Bitwarden compatibility", "Disabled"), compatibility.texts())
                }
                wizardScene(width, 800, 1f, direction, content = { BackupSetupReviewPreview() }) {
                    assertSummaryColumns("Backup location", "Backup password", direction)
                }
            }
        }
    }

    private fun ImageComposeScene.assertSummaryColumns(
        first: String,
        second: String,
        direction: LayoutDirection,
    ) {
        val starts = listOf(first, second).map { title ->
            val label = textNode(title)
            val value = textNode(nodeWithText(title).texts().last())
            assertEquals(
                label.positionInRoot.y + label.textLayout().firstBaseline,
                value.positionInRoot.y + value.textLayout().firstBaseline,
                absoluteTolerance = 1f,
            )
            if (direction == LayoutDirection.Ltr) {
                assertTrue(label.boundsInRoot.right < value.boundsInRoot.left)
            } else {
                assertTrue(value.boundsInRoot.right < label.boundsInRoot.left)
            }
            value.positionInRoot.x
        }
        assertEquals(starts.first(), starts.last(), absoluteTolerance = 1f)
    }

    @Test
    fun summaryPreservesWholeWordsAndAnnouncesEachValueWithItsLabel() {
        for ((width, scale) in listOf(320 to 1.5f, 360 to 2f)) {
            wizardScene(width, 800, scale, content = { ExportReviewPreview() }) {
                val title = "Bitwarden compatibility"
                assertWhole(textNode(title))
                assertEquals(listOf(title, "Disabled"), nodeWithText(title).texts())
                assertTrue(textNode("Disabled").positionInRoot.y > textNode(title).positionInRoot.y)
            }
        }
    }
}

class WizardLayoutSceneTest {
    @Test
    fun passwordLabelsFloatAboveTheirInputsAndIdentifyTheInvalidField() {
        for (scale in listOf(1f, 2f)) {
            wizardScene(360, 800, scale, content = { ExportPasswordMismatchPreview() }) {
                val password = "Archive password"
                val confirmation = "Confirm archive password"
                for (label in listOf(password, confirmation)) {
                    val caption = textNode(label)
                    val input = nodeWithDescription(label)
                    assertTrue(input.config.contains(SemanticsProperties.EditableText))
                    assertEquals(1, caption.textLayout().lineCount)
                    assertEquals(caption.positionInRoot.x, input.positionInRoot.x, absoluteTolerance = 1f)
                    assertTrue(caption.boundsInRoot.bottom <= input.boundsInRoot.top)
                }
                assertEquals(listOf(password), focusedNode().config[SemanticsProperties.ContentDescription])
                val message = "The passwords do not match."
                assertEquals(message, nodeWithDescription(confirmation).config[SemanticsProperties.Error])
                val error = nodeWithText(message)
                assertTrue(error.boundsInRoot.height > 0)
                assertTrue(error.boundsInRoot.bottom <= nodeWithText("Continue").boundsInRoot.top)
            }
        }
    }

    @Test
    fun passwordFieldsKeepTheirAccessibleLabelsAtDoubleSize() {
        val setup = AutomaticBackupsPreviewData.setup(step = BackupSetupStep.Protection, password = "sample")
        wizardScene(360, 800, 2f, direction = LayoutDirection.Rtl, content = {
            AutomaticBackupsSetupContent(automaticBackupsSetupPreviewState(setup))
        }) {
            for (label in listOf("Encryption password (optional)", "Confirm backup password")) {
                assertTrue(SemanticsProperties.EditableText in nodeWithDescription(label).config)
            }
        }
        wizardScene(480, 720, 1.6f, direction = LayoutDirection.Rtl, content = { ExportPasswordMismatchPreview() }) {
            val error = textNode("The passwords do not match.").textLayout()
            assertEquals(ResolvedTextDirection.Ltr, error.getParagraphDirection(0))
        }
        wizardScene(360, 320, 2f, content = { ExportPasswordMismatchPreview() }) {
            for (label in listOf("Archive password", "Confirm archive password")) {
                assertTrue(SemanticsProperties.EditableText in nodeWithDescription(label).config)
            }
            val focused = focusedNode()
            val action = nodeWithText("Continue")
            assertTrue(focused.boundsInRoot.height > 0)
            assertTrue(focused.boundsInRoot.bottom <= action.boundsInRoot.top)
        }
    }

    @Test
    fun shortReviewKeepsGuidanceInTheScrollableStep() {
        val data = agentSetupPreviewData(AgentSetupStep.REVIEW).copy(plan = null)
        wizardScene(360, 320, 2f, content = {
            AgentAutomaticSetupContent(data.agent, data.mode, agentSetupPreviewState(data))
        }) {
            val message = nodeWithText("Review the current configuration before continuing.")
            val refresh = nodeWithText("Refresh review")
            assertNull(nodeWithTextOrNull("Check the files below before applying."))
            assertTrue(nodeWithText("Step 2 of 3").boundsInRoot.height > 0)
            assertTrue(message.boundsInRoot.top < refresh.boundsInRoot.top)
            assertTrue(refresh.boundsInRoot.bottom <= 320)
        }
    }

    @Test
    fun verificationFailureIsAnnouncedAndRevealedInAShortWindow() {
        val review = AutomaticBackupsPreviewData.setup(step = BackupSetupStep.Review)
        val data = mutableStateOf(review)
        wizardScene(360, 320, 2f, content = {
            AutomaticBackupsSetupContent(automaticBackupsSetupPreviewState(data.value))
        }) {
            data.value = review.copy(error = "Destination unavailable")
            settle()
            val message = nodeWithText("Destination unavailable")
            val action = nodeWithText("Retry")
            assertEquals(LiveRegionMode.Polite, message.config.getOrNull(SemanticsProperties.LiveRegion))
            assertTrue(message.boundsInRoot.height > 0)
            assertTrue(message.boundsInRoot.top < action.boundsInRoot.top)
        }
    }

    @Test
    fun inspectionRevealsAndAnnouncesTheRetentionWarningBeforeTheSummary() {
        val review = AutomaticBackupsPreviewData.setup(
            step = BackupSetupStep.Review,
            store = AutomaticBackupsPreviewData.webDavStore,
        ).copy(portable = true)
        val data = mutableStateOf(review)
        wizardScene(640, 360, 2f, content = {
            AutomaticBackupsSetupContent(automaticBackupsSetupPreviewState(data.value))
        }) {
            val latest = Instant.fromEpochMilliseconds(1)
            data.value = review.copy(review = BackupDestinationReview("repo", 1, latest))
            settle()
            val warning = mergedNodes().single { node -> node.texts().any { "may delete older snapshots" in it } }
            val date = AutomaticBackupsPreviewData.dateFormatter.formatDateTime(latest)
            assertTrue("This repository has 1 snapshot. The latest is from $date." in warning.texts())
            assertEquals(LiveRegionMode.Polite, warning.config.getOrNull(SemanticsProperties.LiveRegion))
            assertTrue(warning.boundsInRoot.height > 0)
            assertTrue(warning.boundsInRoot.top < nodeWithText("Enable backups").boundsInRoot.top)
            assertTrue(warning.positionInRoot.y < nodeWithText("Backup location").positionInRoot.y)
        }
    }

    @Test
    fun backupGuidanceCoversAllAvailableDestinations() {
        val setup = AutomaticBackupsPreviewData.setup()
        wizardScene(390, 844, 1f, content = {
            AutomaticBackupsSetupContent(automaticBackupsSetupPreviewState(setup))
        }) {
            nodeWithText("Google Drive")
            nodeWithText("Keyguard needs read and write access to the backup location.")
        }
    }

    @Test
    fun keepAllReportsTheExistingSnapshotsWithoutADeletionWarning() {
        val review = AutomaticBackupsPreviewData.setup(BackupSetupStep.Review, AutomaticBackupsPreviewData.webDavStore)
        val latest = Instant.fromEpochMilliseconds(1)
        val data = review.copy(
            portable = true,
            review = BackupDestinationReview("repo", 2, latest),
            config = review.config.copy(retention = BackupRetention(BackupRetention.NEVER_CLEAR_MAX_SNAPSHOTS)),
        )
        wizardScene(360, 800, 1f, content = {
            AutomaticBackupsSetupContent(automaticBackupsSetupPreviewState(data))
        }) {
            val texts = mergedNodes().flatMap { it.texts() }
            val date = AutomaticBackupsPreviewData.dateFormatter.formatDateTime(latest)
            assertTrue("This repository has 2 snapshots. The latest is from $date." in texts)
            assertFalse(texts.any { "may delete older snapshots" in it })
            assertTrue("Keep all snapshots" in texts)
        }
    }

    @Test
    fun refreshedConflictsAreAnnouncedAndVisibleBeforeFileRows() {
        val data = agentSetupPreviewData(AgentSetupStep.REVIEW)
        val state = mutableStateOf(data.copy(operation = AgentSetupOperation.REVIEWING))
        wizardScene(360, 640, 1.5f, content = {
            AgentAutomaticSetupContent(data.agent, data.mode, agentSetupPreviewState(state.value))
        }) {
            val conflict = AgentSetupConflict(AgentSetupConflict.Kind.ZDOTDIR, "/home/alex/.zshenv")
            state.value = data.copy(plan = requireNotNull(data.plan).copy(conflicts = persistentListOf(conflict)))
            settle()
            val notice = nodeWithText("Action required")
            assertEquals(LiveRegionMode.Polite, notice.config.getOrNull(SemanticsProperties.LiveRegion))
            assertTrue(notice.boundsInRoot.height > 0)
            assertTrue(notice.boundsInRoot.top < nodeWithText("Refresh review").boundsInRoot.top)
        }
    }

    @Test
    fun agentReviewLabelsTheHostsAndTerminalsIndependently() {
        for (agent in SetupAgent.entries) {
            val data = agentSetupPreviewData(AgentSetupStep.REVIEW, agent)
            wizardScene(390, 844, 1f, content = {
                AgentAutomaticSetupContent(data.agent, data.mode, agentSetupPreviewState(data))
            }) {
                val hosts = nodeWithTextOrNull("SSH hosts")?.texts()
                val terminals = nodeWithText("Terminals").texts()
                val guidance = textNode("Check the files below before applying.")
                val firstFile = requireNotNull(data.plan).edits.first()
                assertTrue(guidance.positionInRoot.y < textNode(firstFile.path).positionInRoot.y)
                if (agent == SetupAgent.SSH) {
                    assertEquals(listOf("SSH hosts", "All SSH hosts"), hosts)
                } else {
                    assertNull(hosts)
                }
                assertEquals(listOf("Terminals", "Zsh"), terminals)
            }
        }
    }

    @Test
    fun reviewFilePathsKeepTheirLeadingSlashInRtl() {
        val data = agentSetupPreviewData(AgentSetupStep.REVIEW)
        wizardScene(480, 720, 1.6f, direction = LayoutDirection.Rtl, content = {
            AgentAutomaticSetupContent(data.agent, data.mode, agentSetupPreviewState(data))
        }) {
            assertNull(nodeWithTextOrNull("Check the files below before applying."))
            for (edit in requireNotNull(data.plan).edits) {
                val path = textNode(edit.path).textLayout()
                assertEquals(ResolvedTextDirection.Ltr, path.getParagraphDirection(0))
                assertTrue(path.getBoundingBox(0).left < path.getBoundingBox(1).left)
            }
        }
    }
}

private fun wizardScene(
    width: Int,
    height: Int,
    scale: Float,
    direction: LayoutDirection = LayoutDirection.Ltr,
    content: @Composable () -> Unit,
    test: ImageComposeScene.() -> Unit,
) {
    SwingUtilities.invokeAndWait {
        keyboardScene(width, height, Density(1f, scale), direction) {
            WizardPreview { content() }
        }.use { scene ->
            scene.draw()
            scene.settle()
            scene.test()
        }
    }
}
