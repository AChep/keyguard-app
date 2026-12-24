package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.service.browser.WebSelection
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.web_share_address
import com.artemchep.keyguard.res.web_share_attachments_count_plural
import com.artemchep.keyguard.res.web_share_fields_count_plural
import com.artemchep.keyguard.res.web_share_limits_note
import com.artemchep.keyguard.res.web_share_selection_summary
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun webReceiverAddress() = "\u2066${stringResource(Res.string.web_share_address)}\u2069"

@Composable
private fun fieldCount(count: Int) = pluralStringResource(Res.plurals.web_share_fields_count_plural, count, count)

@Composable
private fun attachmentCount(count: Int) =
    pluralStringResource(Res.plurals.web_share_attachments_count_plural, count, count)

@Composable
internal fun WebSelection.selectionSummary() = webSelectionSummary(fields, files)

@Composable
internal fun webSelectionSummary(
    fields: Int,
    files: Int,
) = stringResource(Res.string.web_share_selection_summary, fieldCount(fields), attachmentCount(files))

@Composable
internal fun WebSelection.limitsNote() =
    stringResource(Res.string.web_share_limits_note, fieldCount(maxFields), attachmentCount(maxFiles), sizeLimit)
