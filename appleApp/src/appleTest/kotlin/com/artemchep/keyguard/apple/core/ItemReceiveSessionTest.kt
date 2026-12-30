package com.artemchep.keyguard.apple.core

import com.artemchep.keyguard.common.model.MasterKdf
import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.common.service.vault.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ItemReceiveSessionTest {
    @Test
    fun lockEndsTheObserverOnceAndTheNextUnlockCannotRestartIt() = runTest {
        val session = Session("first")
        val started = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        var current = session.vault()
        val job = launch {
            observeSingleSession(session.id, { current }, { events += "closed" }) {
                events += it.session.id
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    events += "stopped"
                }
            }
        }
        started.await()
        session.retire()
        current = Session("next").vault()
        job.join()
        assertEquals(listOf("first", "closed", "stopped"), events)
    }

    @Test
    fun neitherLockedNorReplacedSessionsCanStartAnInvitation() = runTest {
        var closed = 0
        val session = Session("current")
        for (id in listOf(null, "old", "current")) {
            if (id == "current") session.retire()
            observeSingleSession(id, session::vault, { closed++ }) { error("Unexpected session") }
        }
        assertEquals(3, closed)
    }

    private class Session(override val id: String) : VaultSession {
        override val active = MutableStateFlow(true)

        override fun retire() {
            active.value = false
        }

        override fun close() = retire()

        fun vault() = VaultState.Main(
            masterKey = MasterKey(MasterKdfVersion.V1, byteArrayOf(1)),
            changePassword = VaultState.Main.ChangePassword(
                key = id,
                kdf = MasterKdf.Argon2id.DEFAULT,
                withMasterPassword = VaultState.Main.ChangePassword.WithPassword { _, _ -> error("Unexpected change") },
            ),
            session = this,
        )
    }
}
