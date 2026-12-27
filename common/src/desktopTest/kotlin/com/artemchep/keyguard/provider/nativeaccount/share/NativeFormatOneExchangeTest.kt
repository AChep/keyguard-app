package com.artemchep.keyguard.provider.nativeaccount.share

import app.cash.sqldelight.db.QueryResult
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivalAnswer
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.sessionOf
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A fixed exchange by hand and then in a session. The ids vary, so compare row counts,
 * intake byte totals and the answers to each arrival.
 */
class NativeFormatOneExchangeTest {
    @Test
    fun `a fixed exchange of format 1 reproduces the expected tables, intake and answers`() {
        val host = shareableHost("H")
        val family = host.createCollection("Family")
        val guest = inviteGuest(host, "Ann")
        assertIs<NativeHostAnswer.Signed>(host.grant(family, guest.person, GrantLevel.Edit))
        val first = noteRow("First", notes = "One")
        val second = noteRow("Second", notes = "Two")
        host.saved(NativeChange.NewItem(first, family.toString()))
        host.saved(NativeChange.NewItem(second, family.toString()))
        host.saved(NativeChange.Parts(first.cipherId, listOf(NativePartChange.Set("/notes", text("One, again")))))

        // By hand: what the host hands the guest, bundle by bundle, until it hands nothing more.
        val answers = ArrayList<String>()
        repeat(ROUNDS) {
            handOverByHand(host, guest).bundles.forEach { bundle ->
                answers += takeByHand(guest, host, bundle).summary()
            }
        }
        // The guest writes, and a session carries it back and forth.
        guest.saved(NativeChange.Parts(second.cipherId, listOf(NativePartChange.Set("/notes", text("Two, by Ann")))))
        val run = sessionOf(host, guest)

        val observed = mapOf(
            "answers" to answers,
            "session" to listOf("ends=${run.ends.size}", "settled=${run.settled.size}"),
            "guest" to guest.tables(),
            "host" to host.tables(),
            "intake" to listOf("guest=${guest.intakeSums()}", "host=${host.intakeSums()}"),
        )
        assertEquals(EXPECTED, observed)
    }

    private fun NativeArrivalAnswer.Taken.summary(): String =
        "refused=$refused changed=$changed statements=$statementsChanged payloads=${payloads.size} " +
            "putOff=$putOff spent=$senderSpent waiting=${waiting.size}"

    /** Each table of the native account's, by its rows' count: what does not depend on random ids. */
    private fun SyncDevice.tables(): List<String> = TABLES.map { table ->
        "$table=${count("SELECT count(*) FROM $table")}"
    }

    /** The intake's sums, by kind, whoever they count against. */
    private fun SyncDevice.intakeSums(): String =
        listOf("SELECT kind, sum(bytes) FROM nativeIntake GROUP BY kind ORDER BY kind").let { sql ->
            driver.executeQuery(
                identifier = null,
                sql = sql.single(),
                mapper = { cursor ->
                    val rows = mutableListOf<String>()
                    while (cursor.next().value) rows += "${cursor.getString(0)}:${cursor.getLong(1)}"
                    QueryResult.Value(rows.joinToString(","))
                },
                parameters = 0,
            ).value
        }

    private fun SyncDevice.count(sql: String): Long = driver.executeQuery(
        identifier = null,
        sql = sql,
        mapper = { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L) },
        parameters = 0,
    ).value

    private companion object {
        const val ROUNDS = 3

        val TABLES = listOf(
            "nativeAccountState", "nativeAsk", "nativeBlob", "nativeBlobItem", "nativeBox", "nativeChainTip",
            "nativeCleanup", "nativeCopy", "nativeCopyBlob", "nativeCopyBytes", "nativeCopyEntry",
            "nativeCopyRow", "nativeCopyStatement", "nativeEntry", "nativeEntryNames", "nativeInbox",
            "nativeInboxWait", "nativeIntake", "nativeKey", "nativeName", "nativeOutbox",
            "nativePayload", "nativePeer", "nativeStatement", "nativeVaultIcon", "nativeView",
            "cipher", "collection", "folder",
        )

        val EXPECTED: Map<String, List<String>> = mapOf(
            "answers" to listOf(
                "refused=0 changed=true statements=true payloads=0 putOff=false spent=false waiting=0",
                "refused=0 changed=false statements=false payloads=0 putOff=false spent=false waiting=0",
                "refused=0 changed=false statements=false payloads=0 putOff=false spent=false waiting=0",
            ),
            "session" to listOf("ends=0", "settled=2"),
            "guest" to EXPECTED_TABLES,
            "host" to EXPECTED_TABLES,
            "intake" to listOf("guest=entries:2708,statements:8882", "host=entries:661,statements:3566"),
        )

        /** Each table's rows on each side, the same on both once they synced. */
        private val EXPECTED_TABLES: List<String> get() = listOf(
            "nativeAccountState=1", "nativeAsk=0", "nativeBlob=0", "nativeBlobItem=0", "nativeBox=2",
            "nativeChainTip=1", "nativeCleanup=0", "nativeCopy=0", "nativeCopyBlob=0", "nativeCopyBytes=0",
            "nativeCopyEntry=0", "nativeCopyRow=0", "nativeCopyStatement=0", "nativeEntry=5", "nativeEntryNames=2",
            "nativeInbox=0", "nativeInboxWait=0", "nativeIntake=2", "nativeKey=1", "nativeName=2",
            "nativeOutbox=0", "nativePayload=5", "nativePeer=1", "nativeStatement=6",
            "nativeVaultIcon=0", "nativeView=2", "cipher=2", "collection=1", "folder=0",
        )
    }
}
