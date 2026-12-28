package com.artemchep.keyguard.apple.auth

import com.artemchep.keyguard.apple.core.KeyguardCancellable
import kotlin.test.Test
import kotlin.test.assertEquals

class MasterPasswordSessionTest {
    @Test
    fun `forms keep passwords options and submit callbacks with their owner`() {
        val first = Source()
        val second = Source()
        val firstFrames = mutableListOf<MasterPasswordSnapshot>()
        val secondFrames = mutableListOf<MasterPasswordSnapshot>()
        val calls = mutableListOf<String>()
        first.session.observe { firstFrames += it }
        second.session.observe { secondFrames += it }
        first.publish(MasterPasswordSnapshot.empty.copy(password = "first"), actions("A", calls))
        second.publish(MasterPasswordSnapshot.empty.copy(password = "second"), actions("B", calls))
        first.session.setPassword("edited")
        second.session.setBiometric(true)
        first.session.setCrashlytics(false)
        first.session.kdf.setMemory("128")
        second.session.kdf.test()
        second.session.setKdfExpanded(true)
        second.session.submit()
        assertEquals(
            listOf(
                "A:password:edited", "B:biometric:true", "A:crashlytics:false",
                "A:kdf.memory:128", "B:kdf.test", "B:kdf.expanded:true", "B:submit",
            ),
            calls,
        )
        assertEquals("first", firstFrames.last().password)
        assertEquals("second", secondFrames.last().password)

        first.session.close()
        first.publish(MasterPasswordSnapshot.empty, actions("late", calls))
        invokeAll(first.session)
        second.session.setPassword("still open")
        assertEquals(1, firstFrames.size)
        assertEquals("B:password:still open", calls.last())
        assertEquals(8, calls.size)
        assertEquals(1, first.cancellations)
        assertEquals(0, second.cancellations)
        second.session.close()
    }

    private fun invokeAll(session: MasterPasswordSession) {
        session.setPassword("late")
        session.setBiometric(true)
        session.setCrashlytics(true)
        session.kdf.setIterations("4")
        session.kdf.setMemory("128")
        session.kdf.setParallelism("2")
        session.kdf.reset()
        session.kdf.test()
        session.setKdfExpanded(true)
        session.submit()
    }

    private fun actions(owner: String, calls: MutableList<String>) = MasterPasswordActions(
        setPassword = { calls += "$owner:password:$it" },
        setBiometric = { calls += "$owner:biometric:$it" },
        setCrashlytics = { calls += "$owner:crashlytics:$it" },
        kdf = MasterKdfHandlers(
            setIterations = { calls += "$owner:kdf.iterations:$it" },
            setMemory = { calls += "$owner:kdf.memory:$it" },
            setParallelism = { calls += "$owner:kdf.parallelism:$it" },
            reset = { calls += "$owner:kdf.reset" },
            test = { calls += "$owner:kdf.test" },
        ),
        setKdfExpanded = { calls += "$owner:kdf.expanded:$it" },
        submit = { calls += "$owner:submit" },
    )

    private class Source {
        lateinit var publish: (MasterPasswordSnapshot, MasterPasswordActions) -> Unit
        var cancellations = 0
        val session = MasterPasswordSession { publish ->
            this.publish = publish
            KeyguardCancellable { cancellations++ }
        }
    }
}
