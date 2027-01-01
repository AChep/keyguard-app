package com.artemchep.keyguard.feature.detail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.ui.totp.TotpCodeState
import com.artemchep.keyguard.ui.totp.countdown
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

/** The badge and the menu use one code. Only the badge observes the countdown. */
@OptIn(ExperimentalCoroutinesApi::class)
fun StateFlow<VaultViewItem.Totp.LocalState>.detailCodeFlow(): Flow<TotpCodeState> = flatMapLatest { state ->
    state.code?.countdown() ?: flowOf(if (state.failed) TotpCodeState.Error else TotpCodeState.Loading)
}

@Composable
fun VaultViewItem.Totp.rememberDetailCodeState(): State<TotpCodeState> =
    remember(localStateFlow) { localStateFlow.detailCodeFlow() }
        .collectAsStateWithLifecycle(initialValue = TotpCodeState.Loading)
