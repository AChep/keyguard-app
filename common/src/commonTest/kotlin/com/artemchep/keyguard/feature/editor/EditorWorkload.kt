package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.VaultListFixture
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.time.Duration.Companion.minutes

/** Keep editor changes, row subscriptions and the test driver on one scheduler. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun editorWorkload(block: suspend TestScope.() -> Unit) = runTest(timeout = 5.minutes) {
    Dispatchers.setMain(StandardTestDispatcher(testScheduler))
    try {
        block()
    } finally {
        Dispatchers.resetMain()
    }
}

internal fun TestScope.editorScreen(): AddStateTestScope {
    val context = backgroundScope.coroutineContext
    return AddStateTestScope(CoroutineScope(context + Job(context.job)))
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.closeEditor(screen: AddStateTestScope) {
    val job = screen.coroutineContext.job
    job.cancel()
    runCurrent()
    check(job.isCompleted)
}

internal fun editorItem(count: Int) = createSecret(
    id = "item",
    type = DSecret.Type.SecureNote,
    fields = List(count) {
        DSecret.Field(
            name = "Field $it",
            value = "Value $it",
            type = DSecret.Field.Type.Text,
            elementId = ElementId("row-$it"),
        )
    },
)

internal fun VaultListFixture.refresh(item: DSecret) {
    val last = updates.value.version
    updates.value = EditSource(item, last.copy(counter = last.counter + 1))
}
