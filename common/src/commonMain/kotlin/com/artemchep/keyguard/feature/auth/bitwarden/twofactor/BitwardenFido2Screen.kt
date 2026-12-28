package com.artemchep.keyguard.feature.auth.bitwarden.twofactor

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.fido2.Fido2PromptEffect

@Composable
internal fun ColumnScope.LoginOtpScreenContentFido2WebAuthn(
    screenScope: LoginOtpScreenScope,
    state: BitwardenLoginTwofaState.Fido2WebAuthn,
) {
    Fido2PromptEffect(state.prompts)
    LoginOtpScreenContentFido2WebAuthnBrowser(screenScope, state)
    LoginOtpRememberMeItem(
        checked = state.rememberMe.checked,
        onCheckedChange = state.rememberMe.onChange,
    )
}
