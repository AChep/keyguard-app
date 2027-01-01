package com.artemchep.keyguard.feature.detail

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.auth.AccountViewRouteFactory
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.vault_view_created_at_label
import com.artemchep.keyguard.res.vault_view_revision_label
import com.artemchep.keyguard.res.vault_view_saved_to_account_name_label
import com.artemchep.keyguard.res.vault_view_saved_to_label
import com.artemchep.keyguard.ui.text.annotate
import kotlinx.coroutines.flow.flow
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Instant

internal fun RememberStateFlowScope.detailFooterItems(
    account: DAccount,
    accountViewRouteFactory: AccountViewRouteFactory,
    formatter: DateFormatter,
    created: Instant?,
    revision: Instant,
) = flow<VaultViewItem> {
    emit(VaultViewItem.Spacer(id = "end.spacer", height = 24.dp))
    emit(savedToAccountLabel(account, accountViewRouteFactory))
    if (created != null) {
        emit(detailDateLabel("created", Res.string.vault_view_created_at_label, created, formatter))
    }
    emit(detailDateLabel("revision", Res.string.vault_view_revision_label, revision, formatter))
}

internal suspend fun RememberStateFlowScope.detailDateLabel(
    id: String,
    label: StringResource,
    date: Instant,
    formatter: DateFormatter,
) = VaultViewItem.Label(
    id = id,
    text = AnnotatedString(translate(label, formatter.formatDateTime(date))),
)

/** The account that owns a vault item or Send. */
internal suspend fun RememberStateFlowScope.savedToAccountLabel(
    account: DAccount,
    accountViewRouteFactory: AccountViewRouteFactory,
): VaultViewItem.Label {
    val link = SpanStyle(textDecoration = TextDecoration.Underline)
    val text = if (account.username != null) {
        annotate(
            Res.string.vault_view_saved_to_label,
            account.username to link,
            account.host to link,
        )
    } else {
        annotate(Res.string.vault_view_saved_to_account_name_label, account.host to link)
    }
    return VaultViewItem.Label(
        id = "account",
        text = text,
        onClick = {
            val route = accountViewRouteFactory.create(account.id)
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )
}
