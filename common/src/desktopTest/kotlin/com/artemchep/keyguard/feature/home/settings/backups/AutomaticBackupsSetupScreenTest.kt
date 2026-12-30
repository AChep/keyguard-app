package com.artemchep.keyguard.feature.home.settings.backups

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.artemchep.keyguard.common.service.backup.BackupDestinationReview
import com.artemchep.keyguard.common.service.backup.BackupStoreConfig
import com.artemchep.keyguard.ui.wizard.renderScene
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Renders real screen components and checks that the primary action stays in the viewport. */
class AutomaticBackupsSetupScreenTest {
    @Test
    fun `named previews render without app services`() {
        SwingUtilities.invokeAndWait {
            (wizardPreviews() + settingsPreviews()).forEach { preview ->
                renderScene(
                    folder = "build/reports/backup-previews",
                    name = preview.name,
                    width = 390,
                    height = preview.height,
                    fontScale = 1f,
                    rtl = false,
                    content = preview.content,
                ) { nodes ->
                    assertTrue(
                        nodes.any { !it.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty() },
                        "${preview.name}: preview renders accessible text without app services",
                    )
                }
            }
        }
    }

    @Test
    fun `steps fit narrow wide dark standard and large text rtl layouts`() {
        val variants = listOf(
            Variant("phone", 390, 844),
            Variant("desktop-dark", 1024, 800, dark = true),
            Variant("compact-standard", 360, 640, expressive = false),
            Variant("rtl-large-text", 390, 844, fontScale = 1.6f, rtl = true),
        )
        SwingUtilities.invokeAndWait {
            variants.forEach { variant ->
                BackupSetupStep.entries.forEach { step ->
                    render(variant, AutomaticBackupsPreviewData.setup(step), "${variant.name}-${step.name}")
                }
            }
            render(
                Variant("portable", 780, 844),
                AutomaticBackupsPreviewData.setup(store = AutomaticBackupsPreviewData.webDavStore)
                    .copy(portable = true),
                "portable-destination",
            )
            render(
                Variant("portable", 780, 844),
                AutomaticBackupsPreviewData.setup(BackupSetupStep.Review, AutomaticBackupsPreviewData.webDavStore).copy(
                    portable = true,
                    review = BackupDestinationReview("repo", 1, kotlin.time.Instant.fromEpochMilliseconds(1)),
                ),
                "portable-review",
            )
            render(
                Variant("error", 390, 844),
                AutomaticBackupsPreviewData.setup(BackupSetupStep.Review, error = "Destination unavailable"),
                "review-error",
            )
            render(
                Variant("busy", 390, 844),
                AutomaticBackupsPreviewData.setup(BackupSetupStep.Review, saving = true),
                "review-verifying",
            )
            render(
                Variant("password", 390, 844),
                AutomaticBackupsPreviewData.setup(
                    BackupSetupStep.Protection,
                    password = "secret",
                    confirmationPassword = "different",
                ),
                "password-mismatch",
            )
            render(
                Variant("destination", 390, 844),
                AutomaticBackupsPreviewData.setup(
                    BackupSetupStep.Destination,
                    store = BackupStoreConfig.WebDav("https://user@example.com"),
                ),
                "destination-error",
            )
        }
    }

    private fun render(variant: Variant, data: BackupSetupData, name: String) {
        renderScene(
            folder = "build/reports/backup-setup",
            name = name,
            width = variant.width,
            height = variant.height,
            fontScale = variant.fontScale,
            rtl = variant.rtl,
            content = {
                AutomaticBackupsPreview(dark = variant.dark, expressive = variant.expressive) {
                    AutomaticBackupsSetupContent(automaticBackupsSetupPreviewState(data))
                }
            },
        ) { nodes ->
            if (data.step == BackupSetupStep.Destination) {
                assertDestinationChoices(nodes, expectedCount = if (data.portable) 2 else 4)
            }
            if (data.step == BackupSetupStep.Review) {
                assertTrue(nodes.any { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { "exclude Sends" in it.text } == true
                })
            }
            val expected = when {
                data.isSaving -> "Verifying destination"
                data.step == BackupSetupStep.Review && data.error != null -> "Retry"
                data.step == BackupSetupStep.Review -> "Enable backups"
                else -> "Continue"
            }
            val action = nodes.firstOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith(expected) } == true
            }
            assertTrue(action != null, "$name: primary action is accessible")
            val bounds = action.boundsInRoot
            assertTrue(bounds.width > 0 && bounds.height > 0, "$name: action has visible bounds")
            assertTrue(bounds.left >= 0 && bounds.right <= variant.width, "$name: action fits horizontally")
            assertTrue(bounds.top >= 0 && bounds.bottom <= variant.height, "$name: action fits vertically")
        }
    }

    private fun assertDestinationChoices(nodes: List<SemanticsNode>, expectedCount: Int) {
        val choices = nodes.filter { it.config.getOrNull(SemanticsProperties.Selected) != null }
        assertEquals(expectedCount, choices.size)
        choices.forEach { choice ->
            assertTrue(choice.config.getOrNull(SemanticsActions.OnClick)?.action != null)
            assertTrue(!choice.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty())
        }
    }

    /** The states of the wizard that the layout test does not render. */
    private fun wizardPreviews() = listOf(
        PreviewCase("destination-empty") { BackupSetupDestinationEmptyPreview() },
        PreviewCase("destination-webdav") { BackupSetupDestinationWebDavPreview() },
        PreviewCase("protection-password") { BackupSetupProtectionPasswordPreview() },
        PreviewCase("discard") { BackupSetupDiscardPreview() },
        PreviewCase("loading") { BackupSetupLoadingPreview() },
    )

    private fun settingsPreviews() = listOf(
        PreviewCase("settings-disabled") { AutomaticBackupsSettingsDisabledPreview() },
        PreviewCase("settings-enabled") { AutomaticBackupsSettingsEnabledPreview() },
        PreviewCase("settings-dark") { AutomaticBackupsSettingsDarkPreview() },
        PreviewCase("setup-intro", height = 400) { AutomaticBackupsSetupIntroPreview() },
        PreviewCase("retention-preset", height = 100) { AutomaticBackupsRetentionPresetPreview() },
        PreviewCase("retention-custom", height = 100) { AutomaticBackupsRetentionCustomPreview() },
        PreviewCase("retention-never-clear", height = 100) { AutomaticBackupsRetentionNeverClearPreview() },
        PreviewCase("disable-action", height = 80) { AutomaticBackupsDisableActionPreview() },
        PreviewCase("status-empty", height = 320) { AutomaticBackupsStatusEmptyPreview() },
        PreviewCase("status-success", height = 320) { AutomaticBackupsStatusSuccessPreview() },
        PreviewCase("status-failure", height = 320) { AutomaticBackupsStatusFailurePreview() },
        PreviewCase("status-skipped", height = 320) { AutomaticBackupsStatusSkippedPreview() },
        PreviewCase("status-running", height = 320) { AutomaticBackupsStatusRunningPreview() },
        PreviewCase("status-preparing", height = 320) { AutomaticBackupsStatusPreparingPreview() },
        PreviewCase("status-expanded", height = 800) { AutomaticBackupsStatusExpandedPreview() },
        PreviewCase("details", height = 1800) { AutomaticBackupsDetailsPreview() },
    )

    private data class PreviewCase(
        val name: String,
        val height: Int = 844,
        val content: @Composable () -> Unit,
    )

    private data class Variant(
        val name: String,
        val width: Int,
        val height: Int,
        val dark: Boolean = false,
        val expressive: Boolean = true,
        val fontScale: Float = 1f,
        val rtl: Boolean = false,
    )
}
