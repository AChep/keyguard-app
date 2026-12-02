package com.artemchep.keyguard.feature.authrequest

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.auth_requests_empty_label
import com.artemchep.keyguard.res.auth_requests_title
import org.jetbrains.compose.resources.stringResource

@Composable
fun AuthRequestsScreen() {
    val state = produceAuthRequestsScreenState()
    AuthRequestContent(
        title = stringResource(Res.string.auth_requests_title),
        emptyText = stringResource(Res.string.auth_requests_empty_label),
        pullToReload = true,
        state = state,
    )
}
