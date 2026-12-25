package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_password

internal const val NATIVE_HOST_PASSWORD_KEY = "app_password"

/** The app password, which a host's command needs; kept only in the live dialog. */
internal suspend fun RememberStateFlowScope.nativeHostPasswordItem() = ConfirmationRoute.Args.Item.StringItem(
    key = NATIVE_HOST_PASSWORD_KEY,
    title = translate(Res.string.app_password),
    type = ConfirmationRoute.Args.Item.StringItem.Type.Password,
    canBeEmpty = false,
    ephemeral = true,
)
