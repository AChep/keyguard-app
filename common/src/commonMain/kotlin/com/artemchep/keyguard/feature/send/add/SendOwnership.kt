package com.artemchep.keyguard.feature.send.add

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBox
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.firstOrNull
import com.artemchep.keyguard.common.model.requiresPremium
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.feature.confirmation.organization.OrganizationConfirmationResult
import com.artemchep.keyguard.feature.confirmation.organization.OrganizationConfirmationRoute
import com.artemchep.keyguard.feature.editor.OwnershipHandle
import com.artemchep.keyguard.feature.editor.accountFlow
import com.artemchep.keyguard.feature.editor.model.EditorOwnership
import com.artemchep.keyguard.feature.editor.ownershipHandle
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.send.canUseAccountForSendType
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

internal suspend fun RememberStateFlowScope.produceOwnershipFlow(
    args: SendAddRoute.Args,
    getAccounts: GetAccounts,
    getProfiles: GetProfiles,
    getCiphers: GetCiphers,
): Pair<OwnershipHandle<SendOwnershipData>, Flow<SendAddState.Ownership>> {
    val readOnly = args.ownershipRo
    val requiresPremium = DSend.requiresPremium(args.type)
    val ownershipHandle = ownershipHandle(
        key = "new_send",
        profilesFlow = combine(
            getAccounts(),
            getProfiles(),
        ) { accounts, profiles ->
            profiles
                .filter { profile ->
                    val account = accounts.firstOrNull(AccountId(profile.accountId))
                        ?: return@filter false
                    canUseAccountForSendType(
                        account = account,
                        profile = profile,
                        type = args.type,
                    )
                }
        },
        ciphersFlow = getCiphers(),
        initialValue = args.initialValue
            ?.let { value ->
                SendOwnershipData(
                    accountId = value.accountId,
                )
            },
        factory = { accountId ->
            SendOwnershipData(
                accountId = accountId,
            )
        },
    )

    val accountFlow = ownershipHandle.accountFlow(readOnly = readOnly)
    return ownershipHandle to combine(
        accountFlow,
    ) { (account) ->
        val flagsPremium =
            OrganizationConfirmationRoute.Args.PREMIUM_ACCOUNT.takeIf { requiresPremium } ?: 0
        val flags = if (readOnly) {
            OrganizationConfirmationRoute.Args.RO_ACCOUNT
        } else {
            0
        } or
            OrganizationConfirmationRoute.Args.HIDE_ORGANIZATION or
            OrganizationConfirmationRoute.Args.HIDE_COLLECTION or
            OrganizationConfirmationRoute.Args.HIDE_FOLDER or
            flagsPremium
        val data = SendAddState.Ownership.Data(
            accountId = account.value,
        )
        val ui = EditorOwnership(
            account = account.element,
            onClick = if (!readOnly) {
                // lambda
                onClick {
                    val route = registerRouteResultReceiver(
                        route = OrganizationConfirmationRoute(
                            args = OrganizationConfirmationRoute.Args(
                                decor = OrganizationConfirmationRoute.Args.Decor(
                                    title = translate(Res.string.save_to),
                                    icon = Icons.Outlined.AccountBox,
                                    note = if (requiresPremium) {
                                        SimpleNote(
                                            text = translate(Res.string.bitwarden_premium_required),
                                            type = SimpleNote.Type.INFO,
                                        )
                                    } else {
                                        null
                                    },
                                ),
                                flags = flags,
                                accountId = account.value,
                                accountType = AccountType.BITWARDEN,
                            ),
                        ),
                    ) { result ->
                        if (result is OrganizationConfirmationResult.Confirm) {
                            val newState = SendOwnershipData(
                                accountId = result.accountId,
                            )
                            ownershipHandle.stateSink.value = newState
                        }
                    }
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                }
            } else {
                null
            },
        )
        SendAddState.Ownership(
            data = data,
            ui = ui,
        )
    }
}
