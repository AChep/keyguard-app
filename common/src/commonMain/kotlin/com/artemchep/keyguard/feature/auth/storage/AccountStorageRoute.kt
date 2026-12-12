package com.artemchep.keyguard.feature.auth.storage

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.DSendFilter
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.VaultRoute
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.send.SendRoute

internal data class AccountStorageRoute(val accountId: String, val type: AccountType) : Route {
    @Composable
    override fun Content() = AccountStorageScreen(this)
}

internal fun attachmentArgs(
    accountId: String,
    title: String,
    trash: Boolean?,
    organizationId: String? = null,
) = VaultRoute.Args(
    appBar = VaultRoute.Args.AppBar(title = title),
    filter = DFilter.And(
        listOf(
            DFilter.ById(accountId, DFilter.ById.What.ACCOUNT),
            DFilter.ById(organizationId, DFilter.ById.What.ORGANIZATION),
            DFilter.ByAttachments,
        ),
    ),
    trash = trash,
    archive = null,
    preselect = false,
    canAddSecrets = false,
)

internal fun fileSendArgs(accountId: String, title: String) = SendRoute.Args(
    appBar = SendRoute.Args.AppBar(title = title),
    filter = DSendFilter.And(
        listOf(
            DSendFilter.ById(accountId, DSendFilter.ById.What.ACCOUNT),
            DSendFilter.ByType(DSend.Type.File),
        ),
    ),
    preselect = false,
    canAddSecrets = false,
)
