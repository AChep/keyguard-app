package com.artemchep.keyguard.feature.home.vault.screen

internal class ReceiveActions(
    val dismiss: () -> Unit,
    val retry: () -> Unit,
    val verify: (String) -> Unit,
    val toggle: (Int) -> Unit,
    val copy: (Int) -> Unit,
    val save: ((Int) -> Unit)?,
    val review: (() -> Unit)?,
)
