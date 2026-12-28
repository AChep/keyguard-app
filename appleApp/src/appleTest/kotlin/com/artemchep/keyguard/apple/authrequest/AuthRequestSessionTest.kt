package com.artemchep.keyguard.apple.authrequest

import com.artemchep.keyguard.apple.core.KeyguardCancellable
import kotlin.test.Test
import kotlin.test.assertEquals

class AuthRequestSessionTest {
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
