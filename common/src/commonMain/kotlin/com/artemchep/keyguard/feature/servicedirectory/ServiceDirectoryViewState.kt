package com.artemchep.keyguard.feature.servicedirectory

import androidx.compose.runtime.Immutable

/** The details of a single service from a directory. */
@Immutable
data class ServiceDirectoryViewState<Model>(
    val model: Model,
    val onClose: () -> Unit,
)
