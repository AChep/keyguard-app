package com.artemchep.keyguard.apple.send

import com.artemchep.keyguard.apple.core.KeyguardCancellable
import kotlin.test.Test
import kotlin.test.assertEquals

class SendDetailSessionTest {
    @Test
    fun `presentations isolate snapshots and all actions even after one closes`() {
        val first = Source()
        val second = Source()
        val firstFrames = mutableListOf<String>()
        val secondFrames = mutableListOf<String>()
        val invoked = mutableListOf<String>()
        first.session.observe(onChange = { firstFrames += it.title }, onTotpChange = {})
        second.session.observe(onChange = { secondFrames += it.title }, onTotpChange = {})
        first.publish(snapshot("A"), actions("A", invoked))
        second.publish(snapshot("B"), actions("B", invoked))
        first.session.invokeAction("item")
        first.session.sendCopy()
        second.session.sendShare()
        second.session.sendEdit()
        assertEquals(listOf("item A", "copy A", "share B", "edit B"), invoked)

        first.session.close()
        first.publish(snapshot("late"), actions("late", invoked))
        first.session.invokeAction("item")
        first.session.sendCopy()
        first.session.sendShare()
        first.session.sendEdit()
        second.publish(snapshot("updated B"), actions("B", invoked))
        second.session.sendCopy()
        assertEquals(listOf("A"), firstFrames)
        assertEquals(listOf("B", "updated B"), secondFrames)
        assertEquals(listOf("item A", "copy A", "share B", "edit B", "copy B"), invoked)
        assertEquals(1, first.cancellations)
        assertEquals(0, second.cancellations)
        second.session.close()
    }

    @Test
    fun `the badge channel clears on lock and ignores callbacks after close`() {
        val source = Source()
        val badges = mutableListOf<SendDetailTotpSnapshot?>()
        val observation = source.session.observe(onChange = {}, onTotpChange = { badges += it })
        val value = SendDetailTotpSnapshot("send", emptyMap())
        source.publishTotp(value)
        source.publishTotp(null)
        assertEquals(listOf(value, null), badges)
        observation.cancel()
        source.publishTotp(value)
        assertEquals(listOf(value, null), badges)
    }

    private fun snapshot(title: String) = SendDetailSnapshot.empty.copy(title = title)

    private fun actions(id: String, invoked: MutableList<String>) = SendDetailActions(
        items = mapOf("item" to { invoked += "item $id" }),
        copy = { invoked += "copy $id" },
        share = { invoked += "share $id" },
        edit = { invoked += "edit $id" },
    )

    private class Source {
        lateinit var publish: (SendDetailSnapshot, SendDetailActions) -> Unit
        lateinit var publishTotp: (SendDetailTotpSnapshot?) -> Unit
        var cancellations = 0
        val session = SendDetailSession { publish, publishTotp ->
            this.publish = publish
            this.publishTotp = publishTotp
            KeyguardCancellable { cancellations++ }
        }
    }
}
