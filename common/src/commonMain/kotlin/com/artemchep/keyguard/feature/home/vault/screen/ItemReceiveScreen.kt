package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.service.browser.BrowserPairingCode
import com.artemchep.keyguard.common.service.browser.ReceiveField
import com.artemchep.keyguard.common.service.browser.ReceiveFile
import com.artemchep.keyguard.common.service.browser.ReceiveStage
import com.artemchep.keyguard.common.service.browser.ReceiveState
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.VisibilityToggle
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemTextContent2
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.defaultClearButton
import com.artemchep.keyguard.ui.icons.KeyguardAttachment
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.monoFontFamily
import com.artemchep.keyguard.ui.wizard.WizardBackButton
import com.artemchep.keyguard.ui.wizard.WizardLayout
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ItemReceiveContent(
    view: ReceiveState,
    seconds: Int,
    actions: ReceiveActions,
) {
    when (view.stage) {
        ReceiveStage.SCAN -> ReceiveInvitation(checkNotNull(view.invitation), seconds, actions.dismiss)

        ReceiveStage.CODE -> ReceiveVerification(seconds, actions)

        ReceiveStage.RECEIVED -> WizardLayout { ReceivedSelection(view, actions) }

        ReceiveStage.CLEARED -> WizardLayout {
            ShareStatusPage(
                title = Res.string.item_receive_title,
                step = view.stage,
                bottomBar = { ShareActionBar(stringResource(Res.string.done), actions.dismiss) },
            ) {
                ShareOutcomeStatus(Res.string.item_receive_cleared_title, ShareOutcome.CLEARED)
            }
        }

        ReceiveStage.FAILED -> WizardLayout {
            ShareStatusPage(
                title = Res.string.item_receive_title,
                step = view.stage,
                onBack = actions.dismiss,
                bottomBar = { ShareActionBar(stringResource(Res.string.retry), actions.retry) },
            ) {
                ShareOutcomeStatus(
                    Res.string.item_receive_failed_title,
                    ShareOutcome.FAILED,
                    stringResource(Res.string.item_receive_failed_text),
                )
            }
        }

        else -> WizardLayout { ReceiveProgress(view, seconds, actions.dismiss) }
    }
}

@Composable
private fun ReceiveVerification(
    seconds: Int,
    actions: ReceiveActions,
) {
    // Never save a verification code to navigation state or the platform bundle.
    var digits by remember { mutableStateOf("") }
    val submit: (() -> Unit)? = if (BrowserPairingCode.isComplete(digits)) ({ actions.verify(digits) }) else null
    WizardLayout { compact ->
        // The landscape keyboard can leave room for just one row. Keep the field
        // in the same composition so opening the keyboard doesn't drop focus.
        val inline = maxHeight < 180.dp + 64.dp * LocalDensity.current.fontScale
        val showCancel = maxHeight >= 480.dp
        ShareStatusPage(
            title = when {
                inline -> null
                compact -> Res.string.vault_share_verify_step_title
                else -> Res.string.item_receive_title
            },
            step = ReceiveStage.CODE,
            onBack = actions.dismiss.takeUnless { showCancel },
            bottomBar = {
                if (!inline) {
                    ShareActionBar(
                        text = stringResource(Res.string.verify),
                        onClick = submit,
                        secondary = if (showCancel) ShareAction(Res.string.cancel, actions.dismiss) else null,
                    )
                }
            },
        ) {
            if (!inline) ShareVerificationHeader(stringResource(Res.string.item_receive_code_text))
            ReceiveCodeRow(
                value = TextFieldModel(text = digits, onChange = { digits = it }),
                inline = inline,
                onBack = actions.dismiss,
                submit = submit,
            )
            if (!inline) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { ShareCountdown(seconds) }
            }
        }
    }
}

@Composable
private fun ReceiveCodeRow(
    value: TextFieldModel,
    inline: Boolean,
    onBack: () -> Unit,
    submit: (() -> Unit)?,
) {
    val label = stringResource(Res.string.verification_code)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = if (inline) 8.dp else Dimens.fieldHorizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (inline) WizardBackButton(onBack)
        FlatTextField(
            modifier = Modifier.weight(1f),
            fieldModifier = if (inline) Modifier.semantics { contentDescription = label } else Modifier,
            label = if (inline) null else label,
            placeholder = if (inline) label else null,
            value = value,
            textStyle = MaterialTheme.typography.titleLarge.copy(
                fontFamily = monoFontFamily,
                textDirection = TextDirection.Ltr,
            ),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.NumberPassword,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { submit?.invoke() }),
            incognito = true,
            singleLine = true,
            clearButton = !inline && defaultClearButton(),
        )
        if (inline) {
            FilledIconButton(onClick = { submit?.invoke() }, enabled = submit != null) {
                Icon(Icons.Outlined.Check, stringResource(Res.string.verify))
            }
        }
    }
}

@Composable
private fun ReceiveProgress(
    view: ReceiveState,
    seconds: Int,
    cancel: () -> Unit,
) {
    val title = when (view.stage) {
        ReceiveStage.CONFIRM -> Res.string.item_receive_confirm_title
        ReceiveStage.READY -> Res.string.item_receive_waiting_title
        ReceiveStage.PREPARING -> Res.string.item_receive_preparing_title
        ReceiveStage.RECEIVING -> Res.string.item_receive_receiving_title
        else -> Res.string.native_sync_connecting
    }
    ShareStatusPage(
        title = Res.string.item_receive_title,
        step = view.stage,
        bottomBar = { ShareActionBar(stringResource(Res.string.cancel), cancel, tonal = true) },
    ) {
        val detail = when (view.stage) {
            ReceiveStage.READY -> stringResource(Res.string.item_receive_waiting_text)

            ReceiveStage.PREPARING,
            ReceiveStage.RECEIVING,
            -> stringResource(Res.string.web_share_keep_open_note)

            else -> null
        }
        val progress = view.progress
        if (progress != null) {
            ShareTransfer(progress, sending = false, seconds = seconds, note = detail)
        } else {
            ShareStatus(title, detail = detail) { ShareCountdown(seconds) }
        }
    }
}

@Composable
private fun ReceivedSelection(
    view: ReceiveState,
    actions: ReceiveActions,
) {
    // Resolve labels before a jump to an offscreen row. A synchronous lazy-list
    // remeasure can otherwise block waiting for its first resource lookup.
    val attachments = stringResource(Res.string.attachments)
    val saveLabels = view.files.map { stringResource(Res.string.item_receive_save_file, it.name) }
    ShareList(
        title = stringResource(Res.string.item_receive_result_title),
        bottomBar = {
            if (actions.review != null) {
                ShareActionBar(
                    text = stringResource(Res.string.item_receive_save_button),
                    wide = true,
                    onClick = actions.review,
                    secondary = ShareAction(Res.string.item_receive_clear_button, actions.dismiss),
                )
            } else {
                ShareActionBar(
                    text = stringResource(Res.string.item_receive_clear_button),
                    onClick = actions.dismiss,
                    tonal = true,
                    wide = true,
                )
            }
        },
    ) {
        itemGroup(view.fields.indices.toList(), key = { "field:$it" }) { index ->
            ReceivedField(view.fields[index], index, actions)
        }
        if (view.files.isNotEmpty()) {
            item("files") { Section(text = attachments) }
            itemGroup(view.files.indices.toList(), key = { "file:$it" }) { index ->
                ReceivedFileRow(view.files[index], saveLabels[index], actions.save?.let { save -> { save(index) } })
            }
        }
    }
}

@Composable
private fun ReceivedFileRow(
    file: ReceiveFile,
    saveLabel: String,
    onSave: (() -> Unit)?,
) {
    FlatItemSimpleExpressive(
        enabled = true,
        leading = icon<RowScope>(Icons.Outlined.KeyguardAttachment),
        title = { Text(file.name, style = LocalTextStyle.current.copy(textDirection = TextDirection.Content)) },
        text = { Text(file.size, style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)) },
        trailing = {
            IconButton(onClick = { onSave?.invoke() }, enabled = onSave != null) {
                Icon(Icons.Outlined.SaveAlt, saveLabel)
            }
        },
    )
}

@Composable
private fun ReceivedField(
    field: ReceiveField,
    index: Int,
    actions: ReceiveActions,
) {
    val name = field.labelPreview ?: field.label.ifBlank { stringResource(Res.string.custom_field) }
    val stacked = LocalDensity.current.fontScale > SHARE_LARGE_TEXT_SCALE
    val buttons = @Composable { FieldActions(name, hidden = field.revealed == null, index, actions) }
    FlatItemLayoutExpressive(
        enabled = true,
        content = {
            FlatItemTextContent2(
                title = {
                    Text(
                        name,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                text = { ReceivedValue(field.revealed) },
            )
        },
        trailing = if (stacked) null else ({ Row(Modifier.align(Alignment.Top)) { buttons() } }),
        footer = if (stacked) {
            {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.contentPadding),
                    horizontalArrangement = Arrangement.End,
                ) {
                    buttons()
                }
            }
        } else {
            null
        },
    )
    if (field.labelPreview != null) {
        ShareFullFieldName(index, field.label)
    }
}

@Composable
private fun FieldActions(
    name: String,
    hidden: Boolean,
    index: Int,
    actions: ReceiveActions,
) {
    val label = stringResource(
        if (hidden) Res.string.item_receive_reveal_field else Res.string.item_receive_hide_field,
        name,
    )
    VisibilityToggle(
        modifier = Modifier.semantics { contentDescription = label },
        visible = !hidden,
        onVisibleChange = { actions.toggle(index) },
    )
    IconButton(onClick = { actions.copy(index) }) {
        Icon(Icons.Outlined.ContentCopy, stringResource(Res.string.item_receive_copy_field, name))
    }
}

private val previewReceiveActions = ReceiveActions({}, {}, {}, {}, {}, {}, {})

@Preview
@Composable
private fun ReceiveResultPreview() {
    WizardPreview {
        ItemReceiveContent(
            ReceiveState(
                ReceiveStage.RECEIVED,
                fields = listOf(
                    ReceiveField("Username", "river@example.org"),
                    ReceiveField("Password"),
                    ReceiveField("Backup code"),
                ),
                files = listOf(ReceiveFile("Recovery kit.pdf", "1.3 MiB")),
            ),
            0,
            previewReceiveActions,
        )
    }
}
