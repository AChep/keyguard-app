package com.artemchep.keyguard.android.util

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

/**
 * Emits each time the app comes back to the foreground, for example
 * after the user returns from the system settings.
 */
fun appResumeEvents(): Flow<Unit> = ProcessLifecycleOwner
    .get()
    .lifecycle
    .resumeEvents()

/** Emits each time the lifecycle resumes, but not for the state it is in on collection. */
internal fun Lifecycle.resumeEvents(): Flow<Unit> = currentStateFlow
    .drop(1)
    .filter { it == Lifecycle.State.RESUMED }
    .map { Unit }
