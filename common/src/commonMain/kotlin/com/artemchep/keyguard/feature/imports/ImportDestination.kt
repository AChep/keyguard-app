package com.artemchep.keyguard.feature.imports

import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.usecase.CommitImportPlan
import com.artemchep.keyguard.feature.confirmation.organization.OrganizationConfirmationResult
import com.artemchep.keyguard.feature.confirmation.organization.OrganizationConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.organization.OrganizationConfirmationRoute.Args
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.collection
import kotlinx.coroutines.launch

/** Pick before claiming the source so cancelling keeps the review and its selections intact. */
internal fun RememberStateFlowScope.chooseImportDestination(
    commit: CommitImportPlan,
    accountId: AccountId,
    createsItems: Boolean,
    onSelected: (String?) -> Unit,
) {
    screenScope.launch {
        val choices = if (createsItems) commit.destinations(setOf(accountId.id))[accountId.id] else null
        if (choices == null || choices.size <= 1) {
            // Pin the only destination too. A permission change must never redirect the import.
            onSelected(choices?.singleOrNull()?.id)
            return@launch
        }
        val args = Args(
            decor = Args.Decor(title = translate(Res.string.collection)),
            accountId = accountId.id,
            organizationId = choices.first().organizationId,
            flags = Args.RO_ACCOUNT or Args.HIDE_ORGANIZATION or Args.HIDE_FOLDER,
        )
        val route = registerRouteResultReceiver(OrganizationConfirmationRoute(args)) { result ->
            if (result is OrganizationConfirmationResult.Confirm && result.accountId == accountId.id) {
                result.collectionsIds.singleOrNull()?.let(onSelected)
            }
        }
        navigate(NavigationIntent.NavigateToRoute(route))
    }
}
