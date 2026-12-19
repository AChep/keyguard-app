package com.artemchep.keyguard.feature.editor.benchmark

import com.artemchep.keyguard.feature.editor.closeEditor
import com.artemchep.keyguard.feature.editor.editorItem
import com.artemchep.keyguard.feature.editor.editorScreen
import com.artemchep.keyguard.feature.editor.editorWorkload
import com.artemchep.keyguard.feature.editor.refresh
import com.artemchep.keyguard.feature.home.vault.add.openVaultList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import java.lang.ref.WeakReference
import kotlin.test.Test

/** Opt in because explicit GC is a JVM diagnostic, unsuitable for the regular CI suite. */
@OptIn(ExperimentalCoroutinesApi::class)
class EditorRetentionTest {
    @Test
    fun closedEditorsAreCollectibleWhileTheirSourcesAreAlive() {
        val sources = mutableListOf<MutableStateFlow<*>>()
        val retired = mutableListOf<WeakReference<*>>()
        editorWorkload {
            val item = editorItem(5)
            repeat(100) {
                val fixture = openVaultList(item, editorScreen())
                sources += fixture.updates
                retired += WeakReference(fixture.editor)
                retired += WeakReference(fixture.form)
                retired += WeakReference(fixture.page)
                fixture.refresh(item.copy(fields = item.fields.reversed()))
                runCurrent()
                check(retired.last().get() === fixture.page)
                fixture.refresh(item.copy(fields = item.fields.drop(1)))
                runCurrent()
                check(retired.last().get() !== fixture.page)
                retired += WeakReference(fixture.page)
                closeEditor(fixture.scope)
            }
        }
        val probe = WeakReference(Any())
        for (attempt in 1..5) {
            // This opt-in diagnostic needs a collection before inspecting weak references.
            @Suppress("ExplicitGarbageCollectionCall")
            System.gc()
            if (probe.refersTo(null) && retired.all { it.refersTo(null) }) break
        }
        check(probe.refersTo(null)) { "No GC observed. Run the diagnostic with explicit GC enabled." }
        val retained = retired.mapNotNull { it.get()?.javaClass?.simpleName }
        println("Retained ${retained.size} of ${retired.size} controllers, forms and pages")
        check(retained.isEmpty()) { retained.groupingBy { it }.eachCount() }
        check(sources.all { it.subscriptionCount.value == 0 })
    }
}
