package com.artemchep.keyguard.feature.navigation.keyboard

data class KeyEventInterceptorRegistration(
    val id: String,
    val block: (KeyPress) -> Boolean,
)
