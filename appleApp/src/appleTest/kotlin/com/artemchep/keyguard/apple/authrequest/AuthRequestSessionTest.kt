package com.artemchep.keyguard.apple.authrequest

import com.artemchep.keyguard.apple.core.KeyguardCancellable
import kotlin.test.Test
import kotlin.test.assertEquals

class AuthRequestSessionTest {
    @Test
    fun `presentations isolate snapshots actions and cancellation`() {
        val first = Source()
        val second = Source()
        val firstFrames = mutableListOf<String?>()
        val secondFrames = mutableListOf<String?>()
        val invoked = mutableListOf<String>()
        val observation = first.session.observe({ firstFrames += it.title() }, {})
        second.session.observe({ secondFrames += it.title() }, {})
        first.publish(snapshot("A"), mapOf("action" to { invoked += "A" }))
        second.publish(snapshot("B"), mapOf("action" to { invoked += "B" }))
        first.session.invokeAction("action")
        second.session.invokeAction("action")
        observation.cancel()
        first.publish(snapshot("late"), mapOf("action" to { invoked += "late" }))
        first.session.invokeAction("action")
        second.publish(snapshot("updated B"), mapOf("action" to { invoked += "updated B" }))
        second.session.invokeAction("action")
        assertEquals(listOf<String?>("A"), firstFrames)
        assertEquals(listOf<String?>("B", "updated B"), secondFrames)
        assertEquals(listOf("A", "B", "updated B"), invoked)
        assertEquals(1, first.cancellations)
        assertEquals(0, second.cancellations)
        second.session.close()
    }

    @Test
    fun `lock clears the list actions and unlock restores only current actions`() {
        val source = Source()
        var screen = AuthRequestScreenSnapshot.empty
        var invoked = 0
        source.session.observe({ screen = it }, {})
        source.publish(snapshot("A"), mapOf("action" to { invoked++ }))
        source.publish(AuthRequestScreenSnapshot.empty, emptyMap())
        source.session.invokeAction("action")
        assertEquals(0, invoked)
        assertEquals(AuthRequestScreenSnapshot.empty, screen)
        source.publish(snapshot("A"), mapOf("action" to { invoked++ }))
        source.session.invokeAction("action")
        assertEquals(1, invoked)
        source.session.close()
    }

    @Test
    fun `an answered request finishes once and ignores late frames and actions`() {
        val source = Source()
        val frames = mutableListOf<String?>()
        var invoked = 0
        var closed = 0
        source.session.observe({ frames += it.title() }, { closed++ })
        source.publish(snapshot("A"), mapOf("action" to { invoked++ }))
        source.session.invokeAction("action")
        source.finish()
        source.finish()
        source.publish(snapshot("late"), mapOf("action" to { invoked++ }))
        source.session.invokeAction("action")
        source.session.close()
        assertEquals(listOf<String?>("A"), frames)
        assertEquals(1, invoked)
        assertEquals(1, closed)
        assertEquals(1, source.cancellations)
    }

    @Test
    fun `a dismissed request does not report its close`() {
        val source = Source()
        var closed = 0
        source.session.observe({}, { closed++ })
        source.session.close()
        source.finish()
        assertEquals(0, closed)
        assertEquals(1, source.cancellations)
    }

    private fun snapshot(title: String) = AuthRequestScreenSnapshot.empty.copy(
        loaded = true,
        rows = listOf(
            AuthRequestRowSnapshot(
                id = "row",
                kind = AuthRequestRowKind.FIELD,
                title = title,
            ),
        ),
    )

    private fun AuthRequestScreenSnapshot.title() = rows.firstOrNull()?.title

    private class Source {
        lateinit var publish: (AuthRequestScreenSnapshot, Map<String, () -> Unit>) -> Unit
        lateinit var finish: () -> Unit
        var cancellations = 0
        val session = AuthRequestSession { publish, finish ->
            this.publish = publish
            this.finish = finish
            KeyguardCancellable { cancellations++ }
        }
    }
}
