package com.artemchep.keyguard.feature.auth.nativeaccount.conflicts

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountLoadError
import com.artemchep.keyguard.feature.auth.nativeaccount.review.NativeReviewRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.NativeItemRow
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.NativeItemsCaption
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.NativeItemsEmpty
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.NativeItemsNote
import com.artemchep.keyguard.feature.auth.nativeaccount.waiting.nativeItemsLoading
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardListScaffold
import com.artemchep.keyguard.feature.navigation.navigationNextEntryOrNull
import com.artemchep.keyguard.feature.twopane.LocalHasDetailPane
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_conflicts_failed
import com.artemchep.keyguard.res.native_conflicts_fields_plural
import com.artemchep.keyguard.res.native_conflicts_intro
import com.artemchep.keyguard.res.native_conflicts_none_left
import com.artemchep.keyguard.res.native_conflicts_title
import com.artemchep.keyguard.res.native_conflicts_view_only
import com.artemchep.keyguard.res.native_items_restricted_text
import com.artemchep.keyguard.ui.wizard.WizardPreview
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeConflictsScreen(state: NativeConflictsState) {
    val detail = if (LocalHasDetailPane.current) navigationNextEntryOrNull()?.route as? NativeReviewRoute.Item else null
    KeyguardListScaffold(Res.string.native_conflicts_title) {
        when (state) {
            NativeConflictsState.Loading -> nativeItemsLoading()

            NativeConflictsState.Empty -> item { NativeItemsEmpty(Res.string.native_conflicts_none_left) }

            NativeConflictsState.Restricted -> item { NativeItemsNote(Res.string.native_items_restricted_text) }

            is NativeConflictsState.Failed -> item {
                NativeAccountLoadError(Res.string.native_conflicts_failed, state.retry)
            }

            is NativeConflictsState.Ready -> {
                item { NativeItemsCaption(Res.string.native_conflicts_intro) }
                itemGroup(state.items, key = { it.id }) { row ->
                    val chosen = detail?.target?.let { it.id == row.id && it.collectionId == row.collectionId } == true
                    ConflictRow(row, chosen)
                }
            }
        }
    }
}

@Composable
private fun ConflictRow(
    row: NativeConflictsState.Row,
    chosen: Boolean,
) {
    NativeItemRow(row.type, row.title, chosen, row.onClick) {
        val count = pluralStringResource(Res.plurals.native_conflicts_fields_plural, row.fields, row.fields)
        val summary = row.collection?.let { stringResource(Res.string.generic_detail_pair, it, count) } ?: count
        Text(summary, style = LocalTextStyle.current.withContentDirection())
        if (row.viewOnly) {
            Text(
                stringResource(Res.string.native_conflicts_view_only),
                style = LocalTextStyle.current.withContentDirection(),
            )
        }
    }
}

@Preview
@Composable
private fun NativeConflictsPreview() {
    WizardPreview {
        NativeConflictsScreen(
            NativeConflictsState.Ready(
                persistentListOf(
                    NativeConflictsState.Row("a", "home", "Home Wi-Fi", "Household", DSecret.Type.Login, 2, false) {},
                    NativeConflictsState.Row("b", "b", "Travel insurance", "Travel", DSecret.Type.SecureNote, 1, true) {
                    },
                    NativeConflictsState.Row("c", "own", "Personal email", "Personal", DSecret.Type.Login, 1, false) {},
                ),
            ),
        )
    }
}
