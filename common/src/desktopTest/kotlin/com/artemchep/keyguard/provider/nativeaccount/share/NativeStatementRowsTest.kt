package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.sync.addDevice
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours

class NativeStatementRowsTest {
    private val host = shareableHost()
    private val guest = inviteGuest(host, "Guest")

    /** The guest adds a device before hearing that the host removed them. */
    private fun lateDevice(): StatementObject {
        host.hostRemove(RemovalTarget.PersonRemove(guest.person))
        val id = addDevice(guest)
        val bytes = guest.locked { checkNotNull(guest.store().statementBytes(id)) }
        return assertIs<Read.Ok<StatementObject>>(Statements(guest.primitives).read(bytes)).value
    }

    @Test
    fun `a void deviceAdd keeps its first receipt time when later kept beside a header`() {
        val late = lateDevice()
        host.locked { db ->
            db.transaction {
                val store = host.store()
                val query = db.nativeStatementQueries.getByStatementId(host.accountId, late.id.toByteArray())
                assertEquals(StatementAnswer.Void, store.takeStatement(late.toByteArray(), host.now))
                val void = query.executeAsOne()
                assertEquals("void", void.state)
                assertNull(void.bytes)
                assertEquals(1L, void.personSigned)
                assertEquals(1L, void.deviceSigned)
                store.keepBeside(late, host.now + 1.hours)
                val kept = query.executeAsOne()
                assertEquals("beside", kept.state)
                assertContentEquals(late.toByteArray(), kept.bytes)
                assertEquals(host.now.toEpochMilliseconds(), kept.receivedAt)
            }
        }
    }

    @Test
    fun `a deviceAdd first kept beside a header records its checks and sequence once`() {
        val late = lateDevice()
        host.locked { db ->
            db.transaction {
                val store = host.store()
                val before = store.stateNumber()
                store.keepBeside(late, host.now)
                store.keepBeside(late, host.now + 1.hours)
                assertEquals(before + 1, store.stateNumber())
                val row = db.nativeStatementQueries
                    .getByStatementId(host.accountId, late.id.toByteArray())
                    .executeAsOne()
                assertEquals("beside", row.state)
                assertEquals("deviceAdd", row.kind)
                assertContentEquals(late.toByteArray(), row.bytes)
                assertEquals(1L, row.personSigned)
                assertEquals(1L, row.deviceSigned)
                assertEquals(host.now.toEpochMilliseconds(), row.receivedAt)
            }
        }
    }
}
